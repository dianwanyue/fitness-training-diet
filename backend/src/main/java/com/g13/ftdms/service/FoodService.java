package com.g13.ftdms.service;

import com.g13.ftdms.common.api.ErrorCode;
import com.g13.ftdms.common.api.PageResult;
import com.g13.ftdms.common.exception.BizException;
import com.g13.ftdms.dto.CatalogDtos;
import com.g13.ftdms.entity.Food;
import com.g13.ftdms.repository.FoodRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 食物库服务（接口族 D1–D2，并为饮食记录提供食物校验与快照计算依据）。
 *
 * <p>可见性规则与动作库一致：公共食物 + 本人自建食物；已停用的食物不出现在列表中，
 * 但历史饮食记录通过快照字段仍可正确展示。个人自定义食物（{@code is_public=0}）
 * 只能由创建者本人新增、修改、停用，其他用户既不可见也不可引用（统一返回 1004）。</p>
 */
@Service
public class FoodService {

    private static final Logger log = LoggerFactory.getLogger(FoodService.class);

    private final FoodRepository foodRepository;

    public FoodService(FoodRepository foodRepository) {
        this.foodRepository = foodRepository;
    }

    /**
     * 分页查询可见食物。
     *
     * @param userId  当前用户
     * @param keyword 名称关键字，空串视为不过滤
     * @param state   生熟状态，空串视为不过滤
     * @param page    页码（1 起）
     * @param size    每页条数
     * @return 分页结果
     */
    @Transactional(readOnly = true)
    public PageResult<CatalogDtos.FoodItem> page(Long userId, String keyword, String state, int page, int size) {
        PageRequest pageRequest = PageRequest.of(page - 1, size);
        Page<Food> result = foodRepository.search(userId, normalize(keyword), normalize(state), pageRequest);
        return PageResult.of(result, f -> new CatalogDtos.FoodItem(
                f.getId(), f.getName(), f.getKcalPer100g(), f.getState(), f.getIsPublic()));
    }

    /**
     * 查询食物详情。
     *
     * @param userId 当前用户
     * @param id     食物编号
     * @return 完整营养信息
     * @throws BizException 1004 不存在、已停用或不可见
     */
    @Transactional(readOnly = true)
    public CatalogDtos.FoodDetail detail(Long userId, Long id) {
        return toDetail(loadVisible(userId, id));
    }

    /**
     * 内部能力：加载并校验"可用于新增饮食记录"的食物。
     *
     * @param userId 当前用户
     * @param foodId 食物编号
     * @return 食物实体
     * @throws BizException 1004 不存在、已停用或不可见
     */
    @Transactional(readOnly = true)
    public Food loadVisible(Long userId, Long foodId) {
        Food food = foodRepository.findById(foodId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "食物不存在"));
        boolean isPublic = food.getIsPublic() != null && food.getIsPublic() == 1;
        if (!isPublic && !userId.equals(food.getCreatedBy())) {
            // 与他人私有食物同等处理为"不存在"，不泄露该编号是否存在
            throw new BizException(ErrorCode.NOT_FOUND, "食物不存在");
        }
        if (!"ACTIVE".equals(food.getStatus())) {
            throw new BizException(ErrorCode.NOT_FOUND, "食物已停用");
        }
        return food;
    }

    /**
     * 内部能力：按编号加载食物（不限状态），供修改历史饮食记录时重算快照。
     *
     * @param foodId 食物编号
     * @return 食物实体
     * @throws BizException 1004 食物已被物理删除
     */
    @Transactional(readOnly = true)
    public Food loadForRecalculate(Long foodId) {
        return foodRepository.findById(foodId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "记录关联的食物已不存在，无法重算营养值"));
    }

    /**
     * 内部能力：按编号取食物名称（不判断状态，供历史记录展示）。
     *
     * @param foodId 食物编号
     * @return 食物名称
     * @throws BizException 1004 食物已被物理删除
     */
    @Transactional(readOnly = true)
    public String nameOf(Long foodId) {
        return foodRepository.findById(foodId)
                .map(Food::getName)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "食物不存在"));
    }

    /**
     * 新增个人自定义食物。
     *
     * @param userId  当前用户
     * @param request 营养与来源信息
     * @return 新建后的完整详情（isPublic=0）
     */
    @Transactional
    public CatalogDtos.FoodDetail createCustom(Long userId, CatalogDtos.PersonalFoodRequest request) {
        Food food = new Food();
        food.setIsPublic(0);
        food.setCreatedBy(userId);
        food.setStatus("ACTIVE");
        apply(request, food);
        Food saved = foodRepository.save(food);
        log.info("新增自定义食物 userId={} foodId={} name={}", userId, saved.getId(), saved.getName());
        return toDetail(saved);
    }

    /**
     * 修改本人自定义食物（整单替换营养与来源）。公共食物不可经此接口修改。
     *
     * @param userId  当前用户
     * @param id      食物编号
     * @param request 新的营养与来源信息
     * @return 修改后的详情
     * @throws BizException 1004 不存在、已停用或不属于本人
     */
    @Transactional
    public CatalogDtos.FoodDetail updateCustom(Long userId, Long id, CatalogDtos.PersonalFoodRequest request) {
        Food food = loadOwnedCustom(userId, id);
        apply(request, food);
        Food saved = foodRepository.save(food);
        log.info("修改自定义食物 userId={} foodId={} name={}", userId, id, saved.getName());
        return toDetail(saved);
    }

    /**
     * 停用（删除）本人自定义食物。采用停用而非物理删除：历史饮食记录仍能显示名称，
     * 营养汇总继续使用录入时的快照，不受影响。
     *
     * @param userId 当前用户
     * @param id     食物编号
     * @throws BizException 1004 不存在、已停用或不属于本人
     */
    @Transactional
    public void deleteCustom(Long userId, Long id) {
        Food food = loadOwnedCustom(userId, id);
        food.setStatus("DISABLED");
        foodRepository.save(food);
        log.info("停用自定义食物 userId={} foodId={}", userId, id);
    }

    /** 仅允许操作本人创建且仍启用的个人自定义食物 */
    private Food loadOwnedCustom(Long userId, Long id) {
        Food food = foodRepository.findById(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "自定义食物不存在或不属于本人"));
        boolean personal = food.getIsPublic() == null || food.getIsPublic() == 0;
        if (!personal || !userId.equals(food.getCreatedBy()) || !"ACTIVE".equals(food.getStatus())) {
            throw new BizException(ErrorCode.NOT_FOUND, "自定义食物不存在或不属于本人");
        }
        return food;
    }

    /** 把请求字段写入实体（新增与修改共用） */
    private void apply(CatalogDtos.PersonalFoodRequest request, Food food) {
        food.setName(request.name().trim());
        String brand = request.brand() == null ? null : request.brand().trim();
        food.setBrand(brand == null || brand.isEmpty() ? null : brand);
        food.setKcalPer100g(request.kcalPer100g());
        food.setProteinPer100g(request.proteinPer100g());
        food.setCarbPer100g(request.carbPer100g());
        food.setFatPer100g(request.fatPer100g());
        food.setState(request.state());
        food.setSource(request.source().trim());
    }

    /** 实体 → 详情视图 */
    private CatalogDtos.FoodDetail toDetail(Food f) {
        return new CatalogDtos.FoodDetail(f.getId(), f.getName(), f.getBrand(), f.getKcalPer100g(),
                f.getProteinPer100g(), f.getCarbPer100g(), f.getFatPer100g(), f.getState(), f.getSource(),
                f.getIsPublic());
    }

    /** 空串归一化为 null */
    private String normalize(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
