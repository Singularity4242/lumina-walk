package com.luminawalk.ai.dto;

import java.util.List;

/** 结构化地点查询结果：明确区分未知分类与有条件但无匹配地点。 */
public record ShopSearchResultDTO(
        String status,
        String city,
        String category,
        String area,
        List<ShopToolDTO> shops,
        String notice) {
}
