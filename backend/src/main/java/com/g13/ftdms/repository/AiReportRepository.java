package com.g13.ftdms.repository;

import com.g13.ftdms.entity.AiReport;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/**
 * AI 分析报告仓储（G4–G7）。
 *
 * <p>报告按生成时间倒序分页；详情与删除同样带 userId 条件，保证只能操作本人报告。</p>
 */
public interface AiReportRepository extends JpaRepository<AiReport, Long> {

    /**
     * 本人报告分页列表。
     *
     * <p>排序由调用方通过 {@link Pageable} 传入（生成时间倒序 + 主键倒序），
     * 不在方法名里写死 OrderBy：方法名排序会与 Pageable 排序叠加，
     * 且仅有 createdAt 时同一秒内的多条报告顺序不稳定，分页可能出现重复或遗漏。</p>
     */
    Page<AiReport> findByUserId(Long userId, Pageable pageable);

    /** 按主键 + 归属查询 */
    Optional<AiReport> findByIdAndUserId(Long id, Long userId);
}
