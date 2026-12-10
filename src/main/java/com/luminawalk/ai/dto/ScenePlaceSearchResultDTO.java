package com.luminawalk.ai.dto;

import java.util.List;

/** City-scoped scene evidence. A mention is a candidate, not proof that a place is suitable or visitable. */
public record ScenePlaceSearchResultDTO(
        String status,
        String city,
        String scene,
        String category,
        String area,
        List<Hit> hits,
        String notice) {

    public record Hit(ShopToolDTO shop, String evidenceType, Long evidenceId) {
    }
}
