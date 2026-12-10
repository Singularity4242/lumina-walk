package com.luminawalk.service;

import com.luminawalk.dto.Result;
import com.luminawalk.entity.Shop;
import com.baomidou.mybatisplus.extension.service.IService;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

public interface IShopService extends IService<Shop> {

    Result queryById(Long id);

    Result update(Shop shop);

    Result queryShopByType(Integer typeId, Integer current, Double x, Double y);

    List<Shop> searchByCityAndCategory(String city, Long typeId, String area, int limit);

    @Transactional
    Result saveShop(Shop shop);
}
