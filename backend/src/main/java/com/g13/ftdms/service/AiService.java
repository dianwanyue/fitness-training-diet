package com.g13.ftdms.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.g13.ftdms.common.api.ErrorCode;
import com.g13.ftdms.common.api.PageResult;
import com.g13.ftdms.common.exception.BizException;
import com.g13.ftdms.config.AiProperties;
import com.g13.ftdms.dto.AiDtos;
import com.g13.ftdms.entity.AiConsent;
import com.g13.ftdms.entity.AiReport;
import com.g13.ftdms.repository.AiConsentRepository;
import com.g13.ftdms.repository.AiReportRepository;
import com.g13.ftdms.repository.UserAccountRepository;
import com.g13.ftdms.service.ai.AiContentGuard;
import com.g13.ftdms.service.ai.AiMode;
import com.g13.ftdms.service.ai.AiModelClient;
import com.g13.ftdms.service.ai.AiModelException;
import com.g13.ftdms.service.ai.AiReportContent;
import com.g13.ftdms.service.ai.AiRuntimeConfig;
import com.g13.ftdms.service.ai.AiSummary;
import com.g13.ftdms.service.ai.AiSummaryBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

/** AI 健身分析服务（G1–G7）。模型只从预设枚举中选择建议与推荐，所有展示事实来自持久化 DS15 快照。 */
@Service
public class AiService {
    private static final Logger log = LoggerFactory.getLogger(AiService.class);
    private static final String DEFAULT_SCOPE = "BODY_DIET_TRAINING_30D";
    private static final String GRANTED = "GRANTED";
    private static final String REVOKED = "REVOKED";
    private static final String SUCCESS = "SUCCESS";
    private static final String DEGRADED = "DEGRADED";
    private static final String DEGRADED_NOTICE = "模型服务暂不可用或未返回有效建议，本次仅保留统计值、未生成解释文本；请稍后重试。系统不会编造分析结论。本结果仅供一般健身参考。";
    private static final String LEGACY_NOTICE = "此报告没有可验证的后端正文版本，仅保留统计摘要，不展示原有解释。可在有效授权下重新生成。";
    private static final String SUCCESS_NOTICE = "正文事实由后端统计摘要生成；模型仅从预设建议与推荐中各选择一项。已记录摄入不代表全天实际摄入，本报告仅供一般健身参考，不构成医疗或营养处方。";

    private final AiConsentRepository consentRepository;
    private final AiReportRepository reportRepository;
    private final UserAccountRepository userRepository;
    private final AiSummaryBuilder summaryBuilder;
    private final AiModelClient modelClient;
    private final AiRuntimeConfig runtimeConfig;
    private final AiProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final TransactionTemplate finalizeTransaction;

    public AiService(AiConsentRepository consentRepository, AiReportRepository reportRepository,
                     UserAccountRepository userRepository, AiSummaryBuilder summaryBuilder, AiModelClient modelClient,
                     AiRuntimeConfig runtimeConfig, AiProperties properties, ObjectMapper objectMapper, Clock clock,
                     PlatformTransactionManager transactionManager) {
        this.consentRepository = consentRepository;
        this.reportRepository = reportRepository;
        this.userRepository = userRepository;
        this.summaryBuilder = summaryBuilder;
        this.modelClient = modelClient;
        this.runtimeConfig = runtimeConfig;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.finalizeTransaction = new TransactionTemplate(transactionManager);
    }

    @Transactional(readOnly = true)
    public AiDtos.ConsentResponse consent(Long userId) {
        return consentRepository.findFirstByUserIdOrderByIdDesc(userId)
                .map(c -> new AiDtos.ConsentResponse(GRANTED.equals(c.getStatus()),
                        c.getScope(), c.getGrantedAt(), c.getRevokedAt()))
                .orElseGet(() -> new AiDtos.ConsentResponse(false, DEFAULT_SCOPE, null, null));
    }

    @Transactional
    public AiDtos.ConsentGrantResponse grant(Long userId, String scope) {
        if (!DEFAULT_SCOPE.equals(scope)) {
            throw BizException.param("授权范围首版仅支持 " + DEFAULT_SCOPE);
        }
        lockAccount(userId);
        AiConsent latest = consentRepository.findFirstByUserIdOrderByIdDesc(userId).orElse(null);
        if (latest != null && GRANTED.equals(latest.getStatus())) {
            return new AiDtos.ConsentGrantResponse(true, latest.getScope(), latest.getGrantedAt());
        }
        AiConsent consent = new AiConsent();
        consent.setUserId(userId);
        consent.setScope(scope);
        consent.setGrantedAt(now());
        consent.setStatus(GRANTED);
        AiConsent saved = consentRepository.save(consent);
        log.info("AI 授权 userId={} consentId={}", userId, saved.getId());
        return new AiDtos.ConsentGrantResponse(true, saved.getScope(), saved.getGrantedAt());
    }

    @Transactional
    public AiDtos.ConsentRevokeResponse revoke(Long userId) {
        lockAccount(userId);
        AiConsent latest = requireConsent(userId);
        LocalDateTime revokedAt = now();
        latest.setStatus(REVOKED);
        latest.setRevokedAt(revokedAt);
        consentRepository.save(latest);
        log.info("AI 授权撤回 userId={} consentId={}", userId, latest.getId());
        return new AiDtos.ConsentRevokeResponse(false, revokedAt);
    }

    /** 慢模型调用期间不持有事务或用户锁。保存前以短事务重新验证原授权。 */
    public AiDtos.ReportResponse generate(Long userId, Integer periodDays) {
        int period = periodDays == null ? 30 : periodDays;
        if (period != 7 && period != 30) {
            throw BizException.param("分析区间只能是 7 或 30 天");
        }
        Long consentId = requireConsent(userId).getId();
        LocalDate to = LocalDate.now(clock);
        LocalDate from = to.minusDays(period - 1L);
        AiSummary summary = summaryBuilder.build(userId, period, from, to);
        if (summary.validDays() < properties.getMinValidDays()) {
            throw new BizException(ErrorCode.AI_INSUFFICIENT_DATA,
                    "分析区间内有效记录少于 " + properties.getMinValidDays() + " 天，暂不生成报告");
        }
        String summaryJson = summaryBuilder.toJson(summary);
        AiContentGuard.Allowed allowed = AiContentGuard.allowed(summary);
        assertSameConsent(userId, consentId);

        AiReport report = new AiReport();
        report.setUserId(userId);
        report.setPeriodStart(from);
        report.setPeriodEnd(to);
        report.setSummaryJson(summaryJson);
        AiMode modeAtStart = runtimeConfig.mode();
        report.setModelName(modelNameFor(modeAtStart));
        report.setModelVersion(modelVersionFor(modeAtStart));
        report.setContent("");
        report.setStatus(DEGRADED);
        try {
            AiModelClient.Result result = modelClient.selectSuggestion(summaryJson, allowed);
            AiContentGuard.Selection selection = AiContentGuard.parseSelection(result.content(), allowed, objectMapper);
            report.setContent(AiContentGuard.storageValue(selection));
            if (result.mode() != null) {
                report.setModelName(modelNameFor(result.mode()));
            }
            report.setModelVersion(result.model());
            report.setStatus(SUCCESS);
        } catch (AiModelException ex) {
            log.warn("AI 模型调用失败，按 DEGRADED 落库 userId={} mode={} reason={}", userId, modeAtStart, ex.getMessage());
        }

        AiReport saved = finalizeTransaction.execute(tx -> {
            lockAccount(userId);
            assertSameConsent(userId, consentId);
            report.setCreatedAt(now());
            return reportRepository.save(report);
        });
        JsonNode savedSummary = parseSummary(saved.getSummaryJson());
        Presentation presentation = presentation(saved, savedSummary);
        log.info("AI 报告生成 userId={} reportId={} status={} validDays={}",
                userId, saved.getId(), presentation.status(), summary.validDays());
        return new AiDtos.ReportResponse(saved.getId(), saved.getPeriodStart(), saved.getPeriodEnd(),
                periodDays(saved), presentation.status(), presentation.content(), saved.getModelName(), saved.getModelVersion(),
                validDays(savedSummary), saved.getCreatedAt(), presentation.notice());
    }

    @Transactional(readOnly = true)
    public PageResult<AiDtos.ReportSummary> list(Long userId, int page, int size) {
        PageRequest request = PageRequest.of(page - 1, size,
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
        Page<AiReport> result = reportRepository.findByUserId(userId, request);
        List<AiDtos.ReportSummary> list = result.getContent().stream().map(report -> {
            JsonNode snapshot = parseSummary(report.getSummaryJson());
            return new AiDtos.ReportSummary(report.getId(), report.getPeriodStart(), report.getPeriodEnd(),
                    periodDays(report), presentation(report, snapshot).status(), validDays(snapshot), report.getCreatedAt());
        }).toList();
        return PageResult.of(list, page, size, result.getTotalElements());
    }

    @Transactional(readOnly = true)
    public AiDtos.ReportDetail detail(Long userId, Long id) {
        AiReport report = findReport(userId, id);
        JsonNode summary = parseSummary(report.getSummaryJson());
        Presentation presentation = presentation(report, summary);
        return new AiDtos.ReportDetail(report.getId(), report.getPeriodStart(), report.getPeriodEnd(),
                periodDays(report), presentation.status(), presentation.content(), summary, report.getModelName(),
                report.getModelVersion(), validDays(summary), report.getCreatedAt(), presentation.notice());
    }

    @Transactional
    public void delete(Long userId, Long id) {
        reportRepository.delete(findReport(userId, id));
        log.info("AI 报告删除 userId={} reportId={}", userId, id);
    }

    private AiReport findReport(Long userId, Long id) {
        return reportRepository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "报告不存在或不属于本人"));
    }

    private void lockAccount(Long userId) {
        userRepository.findLockedById(userId).orElseThrow(AiService::unauthorized);
    }

    private AiConsent requireConsent(Long userId) {
        return consentRepository.findFirstByUserIdOrderByIdDesc(userId)
                .filter(c -> GRANTED.equals(c.getStatus()) && DEFAULT_SCOPE.equals(c.getScope()))
                .orElseThrow(AiService::unauthorized);
    }

    private void assertSameConsent(Long userId, Long original) {
        if (!original.equals(requireConsent(userId).getId())) {
            throw new BizException(ErrorCode.AI_NOT_AUTHORIZED, "生成期间 AI 授权已变更，请重新发起分析");
        }
    }

    private static BizException unauthorized() {
        return new BizException(ErrorCode.AI_NOT_AUTHORIZED, "未授权或已撤回 AI 分析授权，请先开启授权");
    }

    /** 报告展示用模型名称，随当前模式区分本地 Ollama 与云端 API */
    private String modelNameFor(AiMode mode) {
        return mode == AiMode.API ? properties.getApi().getModelName() : properties.getModelName();
    }

    /** 报告初始模型标识；API 模式成功后会替换为上游返回的模型标识 */
    private String modelVersionFor(AiMode mode) {
        return mode == AiMode.API ? properties.getApi().getModel() : properties.getModel();
    }

    /** MySQL DATETIME(0) 会舍入小数秒；业务时间进入数据库前先规范到秒。 */
    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
    }

    private Presentation presentation(AiReport report, JsonNode snapshot) {
        if (SUCCESS.equals(report.getStatus())) {
            try {
                AiSummary summary = objectMapper.treeToValue(snapshot, AiSummary.class);
                if (summary != null && report.getPeriodStart().equals(summary.periodStart())
                        && report.getPeriodEnd().equals(summary.periodEnd()) && periodDays(report) == summary.periodDays()
                        && summary.training() != null && summary.intake() != null && summary.weight() != null) {
                    AiContentGuard.Selection selection = AiContentGuard.storedSelection(report.getContent(), summary);
                    if (selection != null) {
                        return new Presentation(SUCCESS, AiReportContent.render(summary, selection), SUCCESS_NOTICE);
                    }
                }
            } catch (JsonProcessingException | IllegalArgumentException ex) {
                log.warn("AI 正文版本或摘要格式无效 reportId={}", report.getId());
            }
            return new Presentation(DEGRADED, "", LEGACY_NOTICE);
        }
        return new Presentation(DEGRADED, "", DEGRADED_NOTICE);
    }

    private static int periodDays(AiReport report) {
        return (int) ChronoUnit.DAYS.between(report.getPeriodStart(), report.getPeriodEnd()) + 1;
    }

    private static int validDays(JsonNode snapshot) {
        return snapshot.path("validDays").asInt(0);
    }

    private JsonNode parseSummary(String json) {
        if (json != null && !json.isBlank()) {
            try {
                JsonNode result = objectMapper.readTree(json);
                if (result != null && result.isObject()) {
                    return result;
                }
            } catch (JsonProcessingException ex) {
                log.warn("AI 摘要 JSON 无法解析，返回空对象");
            }
        }
        return objectMapper.createObjectNode();
    }

    private record Presentation(String status, String content, String notice) {
    }
}
