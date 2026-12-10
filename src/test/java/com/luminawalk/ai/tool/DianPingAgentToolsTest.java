package com.luminawalk.ai.tool;

import com.luminawalk.ai.config.AiAgentProperties;
import com.luminawalk.ai.dto.ShopReviewSummaryDTO;
import com.luminawalk.ai.dto.ShopSearchResultDTO;
import com.luminawalk.ai.dto.ScenePlaceSearchResultDTO;
import com.luminawalk.ai.rag.retriever.AiRagRetriever;
import com.luminawalk.entity.Blog;
import com.luminawalk.entity.Shop;
import com.luminawalk.entity.ShopType;
import com.luminawalk.service.IBlogService;
import com.luminawalk.service.IShopService;
import com.luminawalk.service.IShopTypeService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import com.baomidou.mybatisplus.core.conditions.Wrapper;

class DianPingAgentToolsTest {

    @ParameterizedTest
    @ValueSource(ints = {0, 2, 5})
    void shouldDescribeActualAssociatedPhotographySamples(int count) {
        DianPingAgentTools tools = spy(new DianPingAgentTools(mock(IShopService.class), mock(IShopTypeService.class),
                mock(IBlogService.class), mock(AiRagRetriever.class), new AiAgentProperties()));
        doReturn(Collections.nCopies(count, "【逆光人像】拍摄经验")).when(tools).getShopReviewTexts(42L);

        ShopReviewSummaryDTO result = tools.getShopReviewSummary(42L);
        assertEquals(42L, result.getShopId());
        assertEquals(count, result.getSampleCount());
        assertEquals(count, result.getReviewTexts().size());
        verify(tools).getShopReviewTexts(42L);
        assertTrue(result.getSampleSizeNotice().contains("摄影笔记"));
        assertFalse(result.getSampleSizeNotice().contains("探店"));
        if (count == 0) {
            assertTrue(result.getSampleSizeNotice().contains("不能据此总结"));
            assertEquals("", result.getCombinedText());
        }
        else {
            assertTrue(result.getSampleSizeNotice().contains(count + " 条"));
            assertTrue(result.getCombinedText().contains("逆光人像"));
        }
    }

    @Test
    void structuredSearchUsesResolvedCategoryAndExactCityBeforeLimiting() {
        IShopService shops = mock(IShopService.class);
        IShopTypeService types = mock(IShopTypeService.class);
        DianPingAgentTools tools = new DianPingAgentTools(shops, types, mock(IBlogService.class),
                mock(AiRagRetriever.class), new AiAgentProperties());
        ShopType portrait = new ShopType().setId(910001L).setName("人像");
        when(types.list(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class))).thenReturn(List.of(portrait));
        Shop hangzhou = new Shop().setId(920001L).setName("樱花坡草地（演示）")
                .setCity("杭州").setTypeId(910001L).setArea("东湖景区");
        when(shops.searchByCityAndCategory("杭州", 910001L, "东湖景区", 5)).thenReturn(List.of(hangzhou));

        ShopSearchResultDTO result = tools.searchShopsByCityAndCategory(" 杭州 ", " 人像 ", " 东湖景区 ", null);

        assertEquals("OK", result.status());
        assertEquals("杭州", result.shops().get(0).getCity());
        assertEquals(920001L, result.shops().get(0).getShopId());
        verify(shops).searchByCityAndCategory("杭州", 910001L, "东湖景区", 5);
    }

    @Test
    void structuredSearchDistinguishesUnknownCategoryFromNoMatch() {
        IShopService shops = mock(IShopService.class);
        IShopTypeService types = mock(IShopTypeService.class);
        DianPingAgentTools tools = new DianPingAgentTools(shops, types, mock(IBlogService.class),
                mock(AiRagRetriever.class), new AiAgentProperties());
        when(types.list(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class))).thenReturn(List.of());

        assertEquals("UNKNOWN_CATEGORY", tools.searchShopsByCityAndCategory("杭州", "不存在", null, 5).status());
        assertEquals("MISSING_CONDITION", tools.searchShopsByCityAndCategory("", "人像", null, 5).status());

        when(types.list(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class)))
                .thenReturn(List.of(new ShopType().setId(910001L).setName("人像")));
        assertEquals("NO_MATCH", tools.searchShopsByCityAndCategory("上海", "人像", null, 5).status());
        verify(shops).searchByCityAndCategory("上海", 910001L, null, 5);
    }

    @Test
    void sceneSearchFiltersCityBeforeEvidenceAndDoesNotTreatMorningHoursAsSunrise() {
        IShopService shops = mock(IShopService.class);
        IShopTypeService types = mock(IShopTypeService.class);
        IBlogService blogs = mock(IBlogService.class);
        DianPingAgentTools tools = new DianPingAgentTools(shops, types, blogs,
                mock(AiRagRetriever.class), new AiAgentProperties());
        when(types.list(any(Wrapper.class)))
                .thenReturn(List.of(new ShopType().setId(910005L).setName("器材租借")));
        Shop morningMist = new Shop().setId(920012L).setName("梯田晨雾（演示）")
                .setCity("杭州").setArea("南山梯田").setOpenHours("05:00-09:00");
        when(shops.list(any(Wrapper.class))).thenReturn(List.of(morningMist));
        when(blogs.list(any(Wrapper.class))).thenReturn(List.of());

        ScenePlaceSearchResultDTO result = tools.searchPlacesByCityAndScene("杭州", "日出", null, null, 5);

        assertEquals("NO_SCENE_EVIDENCE", result.status());
        verify(shops).list(any(Wrapper.class));
    }

    @Test
    void sceneSearchReturnsLinkedNoteAsEvidenceWithoutClaimingSuitability() {
        IShopService shops = mock(IShopService.class);
        IShopTypeService types = mock(IShopTypeService.class);
        IBlogService blogs = mock(IBlogService.class);
        DianPingAgentTools tools = new DianPingAgentTools(shops, types, blogs,
                mock(AiRagRetriever.class), new AiAgentProperties());
        when(types.list(any(Wrapper.class)))
                .thenReturn(List.of(new ShopType().setId(910005L).setName("器材租借")));
        Shop place = new Shop().setId(920012L).setName("梯田晨雾（演示）").setCity("杭州");
        when(shops.list(any(Wrapper.class))).thenReturn(List.of(place));
        Blog note = new Blog().setId(930001L).setShopId(920012L).setTitle("晨间记录")
                .setContent("笔记提到了日出，但没有核实场地开放情况。");
        when(blogs.list(any(Wrapper.class))).thenReturn(List.of(note));

        ScenePlaceSearchResultDTO result = tools.searchPlacesByCityAndScene("杭州", "日出", null, null, 5);

        assertEquals("OK", result.status());
        assertEquals(920012L, result.hits().get(0).shop().getShopId());
        assertEquals("BLOG_CONTENT", result.hits().get(0).evidenceType());
        assertEquals(930001L, result.hits().get(0).evidenceId());
        assertTrue(result.notice().contains("不证明实际适合拍摄"));
    }
}
