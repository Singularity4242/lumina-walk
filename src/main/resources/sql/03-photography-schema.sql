-- 摄影场景二开：在现有表结构上执行
-- PLACE-01：新增城市字段；本段只执行一次
ALTER TABLE `luminawalk`.`tb_shop`
    ADD COLUMN `city` VARCHAR(64) NULL DEFAULT NULL
    COMMENT '城市，未填写为NULL'
    AFTER `area`;
