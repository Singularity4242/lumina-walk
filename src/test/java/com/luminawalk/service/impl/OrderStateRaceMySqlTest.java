package com.luminawalk.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.luminawalk.component.AppMetrics;
import com.luminawalk.entity.VoucherOrder;
import com.luminawalk.mapper.SeckillVoucherMapper;
import com.luminawalk.mapper.VoucherOrderMapper;
import com.luminawalk.mq.OrderTimeoutListener;
import com.luminawalk.service.IVoucherOrderService;
import com.luminawalk.service.IVoucherService;
import com.luminawalk.utils.RedisIdWorker;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static com.luminawalk.utils.RedisConstants.SECKILL_STOCK_KEY;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Run with -Dtest=OrderStateRaceMySqlTest -Dorder.test.jdbc-url=jdbc:mysql://host:port/order_race_test.
 * Initialize an isolated MySQL database with sql/01-init.sql. The JDBC user and password
 * default to order_race_test and order-race-test-only. Override with order.test.jdbc-user
 * and order.test.jdbc-password if needed. This test sends no real Redis writes or MQ messages.
 */
@SpringJUnitConfig(OrderStateRaceMySqlTest.TestConfig.class)
@EnabledIfSystemProperty(named = "order.test.jdbc-url", matches = ".+")
class OrderStateRaceMySqlTest {
    private static final long USER_ID = 7;
    private static final int INITIAL_STOCK = 3;

    @Autowired private DataSource dataSource;
    @Autowired private IVoucherOrderService orders;
    @Autowired private PaymentServiceImpl payments;
    @Autowired private OrderTimeoutListener timeoutListener;
    @Autowired private StringRedisTemplate redis;
    @Autowired private PauseOrderWrite pauseOrderWrite;
    @Autowired private DataSourceTransactionManager transactionManager;

    private JdbcTemplate jdbc;
    private long id;

    @BeforeEach
    void insertUnpaidOrder() {
        jdbc = new JdbcTemplate(dataSource);
        id = ThreadLocalRandom.current().nextLong(1_000_000_000L, 10_000_000_000L);
        clearInvocations(redis.opsForValue(), redis.opsForSet());
        jdbc.update("""
                INSERT INTO tb_seckill_voucher (voucher_id, stock, begin_time, end_time)
                VALUES (?, ?, NOW() - INTERVAL 1 HOUR, NOW() + INTERVAL 1 HOUR)
                """, id, INITIAL_STOCK);
        jdbc.update("INSERT INTO tb_voucher_order (id, user_id, voucher_id, status) VALUES (?, ?, ?, ?)",
                id, USER_ID, id, VoucherOrder.STATUS_UNPAID);
    }

    @AfterEach
    void removeTestData() {
        jdbc.update("DELETE FROM tb_voucher_order WHERE id = ?", id);
        jdbc.update("DELETE FROM tb_seckill_voucher WHERE voucher_id = ?", id);
    }

    @Test
    void paymentWinsAndLateTimeoutDoesNotCancelOrRestock() throws Exception {
        withOrderWritePaused(() -> {
            deliverTimeout();
            return null;
        }, () -> assertTrue(payments.simulatePaymentCallback(id).getSuccess()));

        assertAll(
                () -> assertEquals(VoucherOrder.STATUS_PAID, orders.getById(id).getStatus()),
                () -> assertEquals(INITIAL_STOCK, stock()),
                () -> verify(redis.opsForValue(), never()).increment(SECKILL_STOCK_KEY + id));
    }

    @Test
    void timeoutWinsAndLatePaymentDoesNotMarkRestockedOrderPaid() throws Exception {
        boolean paid = withOrderWritePaused(() -> payments.simulatePaymentCallback(id).getSuccess(), this::deliverTimeout);

        VoucherOrder order = orders.getById(id);
        assertAll(
                () -> assertFalse(paid),
                () -> assertEquals(VoucherOrder.STATUS_CANCELLED, order.getStatus()),
                () -> assertNull(order.getPayTime()),
                this::assertRestockedOnce);
    }

    @Test
    void overlappingTimeoutHandlersRestockOnlyOnce() throws Exception {
        // One handler is already running when another delivery reaches the service.
        withOrderWritePaused(() -> {
            orders.closeTimeoutOrder(id);
            return null;
        }, this::deliverTimeout);
        deliverTimeout();

        assertEquals(VoucherOrder.STATUS_CANCELLED, orders.getById(id).getStatus());
        assertRestockedOnce();
    }

    @Test
    void settingPaymentMethodCannotOverwriteAConcurrentCancellation() throws Exception {
        boolean created = withOrderWritePaused(
                () -> payments.createPayment(id, VoucherOrder.PAY_TYPE_WECHAT).getSuccess(), this::deliverTimeout);

        VoucherOrder order = orders.getById(id);
        assertAll(
                () -> assertFalse(created),
                () -> assertEquals(VoucherOrder.STATUS_CANCELLED, order.getStatus()),
                () -> assertNull(order.getPayType()),
                this::assertRestockedOnce);
    }

    @Test
    void failedDatabaseRestockLeavesOrderUnpaidWithoutReleasingRedisStock() {
        jdbc.update("DELETE FROM tb_seckill_voucher WHERE voucher_id = ?", id);

        assertThrows(IllegalStateException.class, this::deliverTimeout);
        assertEquals(VoucherOrder.STATUS_UNPAID, orders.getById(id).getStatus());
        verify(redis.opsForValue(), never()).increment(SECKILL_STOCK_KEY + id);
    }

    @Test
    void transactionRollbackDoesNotReleaseRedisReservation() {
        new TransactionTemplate(transactionManager).executeWithoutResult(transaction -> {
            orders.closeTimeoutOrder(id);
            transaction.setRollbackOnly();
        });

        assertEquals(VoucherOrder.STATUS_UNPAID, orders.getById(id).getStatus());
        assertEquals(INITIAL_STOCK, stock());
        verify(redis.opsForValue(), never()).increment(SECKILL_STOCK_KEY + id);
        verify(redis.opsForSet(), never()).remove("seckill:order:" + id, Long.toString(USER_ID));
    }

    @Test
    void repeatedPaymentCallbackKeepsOriginalPaymentTime() {
        assertTrue(payments.simulatePaymentCallback(id).getSuccess());
        var paidAt = orders.getById(id).getPayTime();
        assertNotNull(paidAt);
        jdbc.update("UPDATE tb_voucher_order SET create_time = ? - INTERVAL 1 MINUTE, pay_time = ? - INTERVAL 1 MINUTE WHERE id = ?",
                paidAt, paidAt, id);
        var originalPayTime = orders.getById(id).getPayTime();

        assertTrue(payments.simulatePaymentCallback(id).getSuccess());
        assertEquals(originalPayTime, orders.getById(id).getPayTime());
        assertEquals(INITIAL_STOCK, stock());
    }

    private void deliverTimeout() {
        timeoutListener.onMessage(Long.toString(id));
    }

    private int stock() {
        return jdbc.queryForObject("SELECT stock FROM tb_seckill_voucher WHERE voucher_id = ?", Integer.class, id);
    }

    private void assertRestockedOnce() {
        assertEquals(INITIAL_STOCK + 1, stock());
        verify(redis.opsForValue()).increment(SECKILL_STOCK_KEY + id);
        verify(redis.opsForSet()).remove("seckill:order:" + id, Long.toString(USER_ID));
    }

    private <T> T withOrderWritePaused(Supplier<T> paused, Runnable runFirst) throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        var reachedWrite = new CountDownLatch(1);
        var resumeWrite = new CountDownLatch(1);
        try {
            var result = executor.submit(() -> {
                pauseOrderWrite.currentThread.set(new PauseOrderWrite.Gate(reachedWrite, resumeWrite));
                return paused.get();
            });
            assertTrue(reachedWrite.await(10, TimeUnit.SECONDS), "Concurrent operation never reached its order UPDATE");
            runFirst.run();
            resumeWrite.countDown();
            return result.get(10, TimeUnit.SECONDS);
        } finally {
            resumeWrite.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Intercepts(@Signature(type = Executor.class, method = "update", args = {MappedStatement.class, Object.class}))
    static class PauseOrderWrite implements Interceptor {
        private record Gate(CountDownLatch reachedWrite, CountDownLatch resumeWrite) {}

        private final ThreadLocal<Gate> currentThread = new ThreadLocal<>();

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            Gate gate = currentThread.get();
            MappedStatement statement = (MappedStatement) invocation.getArgs()[0];
            if (gate != null && statement.getId().startsWith(VoucherOrderMapper.class.getName() + ".")) {
                currentThread.remove();
                gate.reachedWrite().countDown();
                assertTrue(gate.resumeWrite().await(10, TimeUnit.SECONDS), "Timed out waiting to resume the order UPDATE");
            }
            return invocation.proceed();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @Import({VoucherOrderServiceImpl.class, PaymentServiceImpl.class, SeckillVoucherServiceImpl.class,
            OrderTimeoutListener.class, PauseOrderWrite.class})
    static class TestConfig {
        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource(System.getProperty("order.test.jdbc-url"),
                    System.getProperty("order.test.jdbc-user", "order_race_test"),
                    System.getProperty("order.test.jdbc-password", "order-race-test-only"));
        }

        @Bean
        DataSourceTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        SqlSessionFactory sqlSessionFactory(DataSource dataSource, PauseOrderWrite pauseOrderWrite) throws Exception {
            var configuration = new MybatisConfiguration();
            configuration.addMapper(VoucherOrderMapper.class);
            configuration.addMapper(SeckillVoucherMapper.class);
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(dataSource);
            factory.setConfiguration(configuration);
            factory.setPlugins(pauseOrderWrite);
            return factory.getObject();
        }

        @Bean
        VoucherOrderMapper voucherOrderMapper(SqlSessionFactory factory) {
            return new SqlSessionTemplate(factory).getMapper(VoucherOrderMapper.class);
        }

        @Bean
        SeckillVoucherMapper seckillVoucherMapper(SqlSessionFactory factory) {
            return new SqlSessionTemplate(factory).getMapper(SeckillVoucherMapper.class);
        }

        @Bean
        @SuppressWarnings("unchecked")
        StringRedisTemplate stringRedisTemplate() {
            var redis = mock(StringRedisTemplate.class);
            ValueOperations<String, String> values = mock(ValueOperations.class);
            SetOperations<String, String> sets = mock(SetOperations.class);
            // Model exclusive ownership per key so different Redis lock keys do not block each other.
            var locks = new ConcurrentHashMap<String, String>();
            when(values.setIfAbsent(anyString(), anyString(), anyLong(), eq(TimeUnit.SECONDS)))
                    .thenAnswer(call -> locks.putIfAbsent(call.getArgument(0), call.getArgument(1)) == null);
            when(redis.execute(any(RedisScript.class), anyList(), anyString())).thenAnswer(call -> {
                List<String> keys = call.getArgument(1);
                return locks.remove(keys.get(0), call.getArgument(2)) ? 1L : 0L;
            });
            when(redis.opsForValue()).thenReturn(values);
            when(redis.opsForSet()).thenReturn(sets);
            return redis;
        }

        @Bean RedisIdWorker redisIdWorker() { return mock(RedisIdWorker.class); }
        @Bean RocketMQTemplate rocketMQTemplate() { return mock(RocketMQTemplate.class); }
        @Bean IVoucherService voucherService() { return mock(IVoucherService.class); }
        @Bean ObjectMapper objectMapper() { return new ObjectMapper(); }
        @Bean AppMetrics appMetrics() { return mock(AppMetrics.class); }
    }
}
