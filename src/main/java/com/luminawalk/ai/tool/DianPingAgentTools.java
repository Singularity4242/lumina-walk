package com.luminawalk.ai.tool;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.luminawalk.ai.config.AiAgentProperties;
import com.luminawalk.ai.dto.BlogVectorHitDTO;
import com.luminawalk.ai.dto.KnowledgeHitDTO;
import com.luminawalk.ai.dto.ShopReviewSummaryDTO;
import com.luminawalk.ai.dto.ShopSearchResultDTO;
import com.luminawalk.ai.dto.ShopToolDTO;
import com.luminawalk.ai.dto.ScenePlaceSearchResultDTO;
import com.luminawalk.ai.rag.retriever.AiRagRetriever;
import com.luminawalk.dto.Result;
import com.luminawalk.entity.Blog;
import com.luminawalk.entity.Shop;
import com.luminawalk.entity.ShopType;
import com.luminawalk.service.IBlogService;
import com.luminawalk.service.IShopService;
import com.luminawalk.service.IShopTypeService;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor

public class DianPingAgentTools {

    private static final int REVIEW_SAMPLE_THRESHOLD = 5;
    private static final int SCENE_CANDIDATE_LIMIT = 200;
    private static final int SCENE_NOTE_LIMIT = 500;

    private final IShopService shopService;

    private final IShopTypeService shopTypeService;

    private final IBlogService blogService;

    private final AiRagRetriever aiRagRetriever;

    private final AiAgentProperties aiAgentProperties;

    @Tool(description = "获取单个摄影地点、商业摄影空间或器材门店的现有资料；均价不是拍摄费用，缺失字段不能自行补齐")
    public ShopToolDTO getShopDetail(@ToolParam(description = "地点或器材门店ID，即 shopId") Long shopId) {
        Result result = shopService.queryById(shopId);
        if (result == null || result.getData() == null) {
            return null;
        }
        return toShopToolDTO((Shop) result.getData());
    }

    @Tool(description = "按分类和坐标搜索摄影地点或器材门店；无完整坐标时仅按分类查询，不能比较距离；此工具没有城市筛选参数")
    public List<ShopToolDTO> searchNearbyShops(
            @ToolParam(description = "平台实际分类ID，不要猜测分类与ID的对应关系") Integer typeId,
            @ToolParam(description = "经度") Double x,
            @ToolParam(description = "纬度") Double y,
            @ToolParam(description = "分页页码") Integer page) {
        int currentPage = page == null || page < 1 ? 1 : page;
        Result result = shopService.queryShopByType(typeId, currentPage, x, y);
        if (result == null || result.getData() == null) {
            return List.of();
        }
        List<Shop> shops = (List<Shop>) result.getData();
        return shops.stream().map(this::toShopToolDTO).toList();
    }

    @Tool(description = "按已核实的城市、平台分类名称和可选商圈精确筛选摄影地点或器材门店；按稳定ID顺序返回，不代表热门或最近；演示地点不可当作真实可到访地点")
    public ShopSearchResultDTO searchShopsByCityAndCategory(
            @ToolParam(description = "用户明确提供的城市名称，例如杭州；不能从坐标或商圈猜测") String city,
            @ToolParam(description = "平台地点分类名称，例如人像、动物、风景、人文、器材租借") String category,
            @ToolParam(description = "商圈精确名称；未指定时传 null", required = false) String area,
            @ToolParam(description = "最多返回几条，默认5，最大10", required = false) Integer topN) {
        String normalizedCity = city == null ? "" : city.trim();
        String normalizedCategory = category == null ? "" : category.trim();
        String normalizedArea = area == null || area.isBlank() ? null : area.trim();
        if (normalizedCity.isEmpty() || normalizedCategory.isEmpty()) {
            return new ShopSearchResultDTO("MISSING_CONDITION", normalizedCity, normalizedCategory,
                    normalizedArea, List.of(), "需要明确的城市和分类名称，不能猜测或跨城推荐。");
        }
        List<ShopType> types = shopTypeService.list(new LambdaQueryWrapper<ShopType>().eq(ShopType::getName, normalizedCategory));
        if (types.size() != 1) {
            return new ShopSearchResultDTO("UNKNOWN_CATEGORY", normalizedCity, normalizedCategory,
                    normalizedArea, List.of(), "未找到唯一的平台分类，请核对分类名称。");
        }
        int limit = topN == null ? 5 : Math.max(1, Math.min(topN, 10));
        List<ShopToolDTO> shops = shopService.searchByCityAndCategory(normalizedCity, types.get(0).getId(), normalizedArea, limit)
                .stream().map(this::toShopToolDTO).toList();
        return new ShopSearchResultDTO(shops.isEmpty() ? "NO_MATCH" : "OK", normalizedCity, normalizedCategory,
                normalizedArea, shops, shops.isEmpty() ? "当前数据库中没有符合全部条件的地点。" : "结果按ID稳定排序，不代表热门或最近；标注演示的地点不可视为真实可到访地点。");
    }

    // 由 PlaceDiscoveryPipeline 传入已校验条件，不向模型开放二次生成场景筛选参数。
    public ScenePlaceSearchResultDTO searchPlacesByCityAndScene(
            String city, String scene, String category, String area, Integer topN) {
        String checkedCity = city == null ? "" : city.trim();
        String checkedScene = scene == null ? "" : scene.trim();
        String checkedCategory = category == null || category.isBlank() ? null : category.trim();
        String checkedArea = area == null || area.isBlank() ? null : area.trim();
        if (checkedCity.isEmpty() || checkedScene.isEmpty()) {
            return new ScenePlaceSearchResultDTO("MISSING_CONDITION", checkedCity, checkedScene,
                    checkedCategory, checkedArea, List.of(), "需要明确的城市和拍摄场景。");
        }

        Long typeId = null;
        if (checkedCategory != null) {
            List<ShopType> types = shopTypeService.list(new LambdaQueryWrapper<ShopType>()
                    .eq(ShopType::getName, checkedCategory));
            if (types.size() != 1) {
                return new ScenePlaceSearchResultDTO("UNKNOWN_CATEGORY", checkedCity, checkedScene,
                        checkedCategory, checkedArea, List.of(), "未找到唯一的平台分类，请核对分类名称。");
            }
            typeId = types.get(0).getId();
        }

        LambdaQueryWrapper<Shop> query = new LambdaQueryWrapper<Shop>()
                .eq(Shop::getCity, checkedCity)
                .eq(checkedArea != null, Shop::getArea, checkedArea);
        if (typeId != null) {
            query.eq(Shop::getTypeId, typeId);
        } else {
            List<ShopType> equipment = shopTypeService.list(new LambdaQueryWrapper<ShopType>()
                    .eq(ShopType::getName, "器材租借"));
            if (equipment.size() != 1) {
                return new ScenePlaceSearchResultDTO("CATEGORY_CONFIG_ERROR", checkedCity, checkedScene,
                        checkedCategory, checkedArea, List.of(), "无法确认器材分类边界，本次不返回可能混入的门店候选。");
            }
            query.ne(Shop::getTypeId, equipment.get(0).getId());
        }
        List<Shop> candidates = shopService.list(query.orderByAsc(Shop::getId)
                .last("LIMIT " + (SCENE_CANDIDATE_LIMIT + 1)));
        if (candidates.size() > SCENE_CANDIDATE_LIMIT) {
            return new ScenePlaceSearchResultDTO("CANDIDATE_LIMIT", checkedCity, checkedScene,
                    checkedCategory, checkedArea, List.of(), "该城市候选过多，请补充分类或商圈后再查；尚不能断言没有场景证据。");
        }
        if (candidates.isEmpty()) {
            return new ScenePlaceSearchResultDTO("NO_CITY_CANDIDATES", checkedCity, checkedScene,
                    checkedCategory, checkedArea, List.of(), "平台地点库中没有符合城市及可选筛选条件的地点记录。");
        }

        List<Long> shopIds = candidates.stream().map(Shop::getId).toList();
        List<Blog> notes = blogService.list(new LambdaQueryWrapper<Blog>()
                .in(Blog::getShopId, shopIds).orderByAsc(Blog::getId)
                .last("LIMIT " + (SCENE_NOTE_LIMIT + 1)));
        if (notes.size() > SCENE_NOTE_LIMIT) {
            return new ScenePlaceSearchResultDTO("EVIDENCE_LIMIT", checkedCity, checkedScene,
                    checkedCategory, checkedArea, List.of(), "关联笔记过多，本次未完成场景证据核对；请缩小筛选范围。");
        }
        Map<Long, List<Blog>> notesByShop = notes.stream()
                .filter(note -> note.getShopId() != null)
                .collect(Collectors.groupingBy(Blog::getShopId));
        int limit = topN == null ? 5 : Math.max(1, Math.min(topN, 10));
        List<ScenePlaceSearchResultDTO.Hit> hits = candidates.stream()
                .map(shop -> sceneEvidence(shop, notesByShop.getOrDefault(shop.getId(), List.of()), checkedScene))
                .filter(hit -> hit != null)
                .limit(limit)
                .toList();
        return new ScenePlaceSearchResultDTO(hits.isEmpty() ? "NO_SCENE_EVIDENCE" : "OK",
                checkedCity, checkedScene, checkedCategory, checkedArea, hits,
                hits.isEmpty() ? "当前地点资料和关联笔记没有明确提及该场景，不能推断适合拍摄。"
                        : "仅表示来源中提及该场景，不证明实际适合拍摄、实时可进入或真实可到访；演示地点仍为虚构数据。");
    }

    private ScenePlaceSearchResultDTO.Hit sceneEvidence(Shop shop, List<Blog> notes, String scene) {
        if (containsScene(shop.getName(), scene)) {
            return new ScenePlaceSearchResultDTO.Hit(toShopToolDTO(shop), "SHOP_NAME", shop.getId());
        }
        if (containsScene(shop.getArea(), scene)) {
            return new ScenePlaceSearchResultDTO.Hit(toShopToolDTO(shop), "SHOP_AREA", shop.getId());
        }
        if (containsScene(shop.getAddress(), scene)) {
            return new ScenePlaceSearchResultDTO.Hit(toShopToolDTO(shop), "SHOP_ADDRESS", shop.getId());
        }
        for (Blog note : notes) {
            if (containsScene(note.getTitle(), scene)) {
                return new ScenePlaceSearchResultDTO.Hit(toShopToolDTO(shop), "BLOG_TITLE", note.getId());
            }
            if (containsScene(note.getContent(), scene)) {
                return new ScenePlaceSearchResultDTO.Hit(toShopToolDTO(shop), "BLOG_CONTENT", note.getId());
            }
        }
        return null;
    }

    private boolean containsScene(String text, String scene) {
        return text != null && text.contains(scene);
    }

    @Tool(description = "按关键词匹配摄影地点或器材门店的名称、商圈和地址；不是独立的城市筛选，需核对候选地址是否符合用户范围")
    public List<ShopToolDTO> searchShopsByKeyword(@ToolParam(description = "搜索关键词") String keyword) {
        return shopService.lambdaQuery()
                .like(Shop::getName, keyword)
                .or(wrapper -> wrapper.like(Shop::getArea, keyword).or().like(Shop::getAddress, keyword))
                .last("limit 10")
                .list()
                .stream()
                .map(this::toShopToolDTO)
                .toList();
    }

    @Tool(description = "搜索平台知识库，返回语义相关片段；需核对是否适用于寻光漫游，旧平台规则不能直接沿用，通用知识不能替代具体券资料")
    public List<KnowledgeHitDTO> searchKnowledgeBase(@ToolParam(description = "用户查询") String query) {
        return aiRagRetriever.searchKnowledge(query);
    }

    @Tool(description = "获取指定地点关联的摄影笔记文本样本，优先返回点赞高的笔记；这是笔记而非消费评论，文本可能被截断，不代表全部笔记")
    public List<String> getShopReviewTexts(@ToolParam(description = "地点或器材门店ID，即 shopId") Long shopId) {
        List<Blog> blogs = blogService.lambdaQuery()
                .eq(Blog::getShopId, shopId)
                .orderByDesc(Blog::getLiked)
                .last("limit " + Math.max(aiAgentProperties.getInsight().getMaxReviewSamples(), 1))
                .list();
        if (CollectionUtils.isEmpty(blogs)) {
            return List.of();
        }
        return blogs.stream()
                .map(blog -> "【" + safe(blog.getTitle()) + "】" + truncate(safe(blog.getContent()), aiAgentProperties.getInsight().getMaxReviewCharsPerSample()))
                .toList();
    }

    @Tool(description = "获取指定地点关联摄影笔记的文本汇总和实际样本量；无笔记不代表已检查全部用户口碑，不得编造拍摄经验")
    public ShopReviewSummaryDTO getShopReviewSummary(@ToolParam(description = "地点或器材门店ID，即 shopId") Long shopId) {
        List<String> reviewTexts = getShopReviewTexts(shopId);
        ShopReviewSummaryDTO dto = new ShopReviewSummaryDTO();
        dto.setShopId(shopId);
        dto.setSampleCount(reviewTexts.size());
        dto.setReviewTexts(reviewTexts);
        dto.setCombinedText(truncate(String.join("\n---\n", reviewTexts), aiAgentProperties.getInsight().getMaxCombinedChars()));
        if (reviewTexts.isEmpty()) {
            dto.setSampleSizeNotice("当前未取得该地点关联的摄影笔记，不能据此总结拍摄经验或用户口碑。");
        }
        else if (reviewTexts.size() < REVIEW_SAMPLE_THRESHOLD) {
            dto.setSampleSizeNotice("当前仅取得 " + reviewTexts.size() + " 条关联摄影笔记样本，样本量较少，结论仅供参考。");
        }
        else {
            dto.setSampleSizeNotice("当前基于 " + reviewTexts.size() + " 条关联摄影笔记样本进行分析，不代表全部笔记。");
        }
        return dto;
    }

    @Tool(description = "搜索地点画像向量，返回语义相关的摄影地点或器材门店候选；语义相关不保证位于用户城市或距离最近")
    public List<ShopToolDTO> vectorSearchShopProfiles(
            @ToolParam(description = "用户查询") String query,
            @ToolParam(description = "召回条数") Integer topK) {
        return aiRagRetriever.searchShopProfiles(query, topK);
    }

    @Tool(description = "搜索摄影笔记向量，返回语义相关笔记样本；可能来自不同地点或未关联地点，不能直接作为指定地点的证据")
    public List<BlogVectorHitDTO> vectorSearchBlogs(
            @ToolParam(description = "用户查询") String query,
            @ToolParam(description = "召回条数") Integer topK) {
        return aiRagRetriever.searchBlogReviews(query, topK);
    }

    @Tool(description = "按指定地点ID搜索摄影笔记向量，返回该地点关联的语义相关笔记样本，用于有来源的地点经验分析")
    public List<BlogVectorHitDTO> vectorSearchBlogsByShop(
            @ToolParam(description = "地点或器材门店ID，即 shopId") Long shopId,
            @ToolParam(description = "用户查询") String query,
            @ToolParam(description = "召回条数") Integer topK) {
        return aiRagRetriever.searchBlogReviewsByShop(shopId, query, topK);
    }


    private ShopToolDTO toShopToolDTO(Shop shop) {
        if (shop == null) {
            return null;
        }
        ShopToolDTO dto = new ShopToolDTO();
        dto.setShopId(shop.getId());
        dto.setName(shop.getName());
        dto.setTypeId(shop.getTypeId());
        dto.setCity(shop.getCity());
        dto.setArea(shop.getArea());
        dto.setAddress(shop.getAddress());
        dto.setAvgPrice(shop.getAvgPrice());
        dto.setRating(shop.getScore() == null ? null : shop.getScore() / 10.0);
        dto.setComments(shop.getComments());
        dto.setSold(shop.getSold());
        dto.setOpenHours(shop.getOpenHours());
        dto.setX(shop.getX());
        dto.setY(shop.getY());
        dto.setDistanceMeters(shop.getDistance());
        return dto;
    }

    private String safe(String text) {
        return text == null ? "" : text;
    }

    private String truncate(String text, int maxLength) {
        if (text == null || text.length() <= maxLength || maxLength <= 0) {
            return text;
        }
        return text.substring(0, maxLength) + "...";
    }
}
