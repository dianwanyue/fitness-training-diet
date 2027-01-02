package com.g13.ftdms.service;

import com.g13.ftdms.dto.FitnessGoalDtos;

import java.util.List;

/**
 * 健身目标与入门预设训练计划目录（根据公开指南整理）。
 *
 * <p>依据：世界卫生组织《身体活动和久坐行为指南（2020）》与《中国人群身体活动指南（2021）》
 * 建议成人每周 150–300 分钟中等强度有氧活动，每周至少 2 天全身主要肌群力量练习；
 * ACSM 2011/2026 抗阻训练立场声明建议新手每周 2–3 天、全身多关节动作、每动作 2–3 组 × 8–12 次、
 * 保留 1–2 次余力并逐步加量；ACSM 2009 减重立场声明指出每周 150–250 分钟中等强度有氧有助于
 * 防止增重，>250 分钟/周配合适度饮食控制才可能获得有临床意义的减重，抗阻训练用于保留去脂体重。
 * 预设面向健康成年人入门使用，不替代医生或专业教练的个体化评估。</p>
 *
 * <p>动作名称与种子动作库（data.sql）一致，绑定时按名称解析为动作编号。</p>
 */
public final class FitnessGoalPresets {

    private FitnessGoalPresets() {
    }

    /** 增肌 */
    private static final FitnessGoalDtos.GoalPresetView MUSCLE_GAIN = new FitnessGoalDtos.GoalPresetView(
            "MUSCLE_GAIN",
            "增肌",
            "以全身力量训练为主，优先增加肌肉量与力量，配合充足蛋白质与适度能量盈余。",
            "增肌入门 · 全身力量三天计划",
            "每周 3 次全身力量训练（隔天进行）；每个动作 2–3 组 × 8–12 次，组间休息 60–90 秒，保留 1–2 次余力；能多完成 1–2 次时下次加 2%–10% 重量。",
            "每周 3 次 · 每次约 40–50 分钟",
            "依据：ACSM 抗阻训练立场声明建议新手每周 2–3 天全身力量训练、每动作 2–3 组 × 8–12 次；ACSM 2026 更新强调每周每肌群累计约 10 组容量、动作质量与长期坚持优先。训练前热身 5–10 分钟，动作不熟悉时先降低重量。",
            List.of(
                    new FitnessGoalDtos.PresetSessionView(1, "增肌入门 · 全身力量 A", "推、拉、蹲基础动作；组间 60–90 秒，保留 1–2 次余力。", List.of(
                            new FitnessGoalDtos.PresetItemView("杠铃深蹲", 3, 10, "徒手或轻重量先熟悉动作轨迹"),
                            new FitnessGoalDtos.PresetItemView("杠铃卧推", 3, 10, "可用哑铃或器械替代"),
                            new FitnessGoalDtos.PresetItemView("杠铃划船", 3, 10, "保持背部平直"),
                            new FitnessGoalDtos.PresetItemView("哑铃肩推", 2, 10, "坐姿更稳定"),
                            new FitnessGoalDtos.PresetItemView("卷腹", 2, 12, "控制节奏")
                    )),
                    new FitnessGoalDtos.PresetSessionView(3, "增肌入门 · 全身力量 B", "髋铰链与上肢推拉；动作质量优先。", List.of(
                            new FitnessGoalDtos.PresetItemView("罗马尼亚硬拉", 3, 10, "哑铃或杠铃，轻重量起步"),
                            new FitnessGoalDtos.PresetItemView("俯卧撑", 3, 10, "可跪姿或扶墙降低难度"),
                            new FitnessGoalDtos.PresetItemView("高位下拉", 3, 10, "肩胛下沉，控制回放"),
                            new FitnessGoalDtos.PresetItemView("侧平举", 2, 12, "小重量"),
                            new FitnessGoalDtos.PresetItemView("平板支撑", 2, 30, "按秒计，30 秒/组")
                    )),
                    new FitnessGoalDtos.PresetSessionView(5, "增肌入门 · 全身力量 C", "下肢与手臂补充；如疲劳可减少 1 组。", List.of(
                            new FitnessGoalDtos.PresetItemView("腿举", 3, 10, "控制膝盖方向"),
                            new FitnessGoalDtos.PresetItemView("上斜哑铃卧推", 3, 10, "轻重量"),
                            new FitnessGoalDtos.PresetItemView("引体向上", 3, 8, "完成不了可用高位下拉替代"),
                            new FitnessGoalDtos.PresetItemView("绳索下压", 2, 12, "大臂贴紧身体"),
                            new FitnessGoalDtos.PresetItemView("杠铃弯举", 2, 12, "轻重量")
                    ))
            )
    );

    /** 减脂减重 */
    private static final FitnessGoalDtos.GoalPresetView FAT_LOSS = new FitnessGoalDtos.GoalPresetView(
            "FAT_LOSS",
            "减脂减重",
            "以中等强度有氧和全身抗阻结合，配合适度热量缺口，尽量保肌肉、稳步减重。",
            "减脂入门 · 力量 + 有氧三天计划",
            "每周 3 次全身抗阻（2 组 × 10–12 次，组间 30–60 秒）+ 每周累计 150–300 分钟中等强度有氧（快走、慢跑、椭圆机均可），有氧可从每次 20 分钟起步逐步增加。",
            "每周 3 次力量 + 3–5 次有氧 · 每次约 40 分钟",
            "依据：WHO 建议成人每周 150–300 分钟中等强度有氧并每周至少 2 天力量练习；ACSM 2009 减重立场声明指出每周 150–250 分钟中等强度活动可防止增重，>250 分钟/周配合适度饮食控制才可能达到有临床意义的减重；抗阻训练不直接减重，但有助于保留去脂体重。不要用过度节食换取快速下降。",
            List.of(
                    new FitnessGoalDtos.PresetSessionView(1, "减脂入门 · 全身循环 A", "力量与有氧结合；组间休息 30–60 秒。", List.of(
                            new FitnessGoalDtos.PresetItemView("腿举", 2, 12, "中等轻重，动作稳定"),
                            new FitnessGoalDtos.PresetItemView("俯卧撑", 2, 10, "可跪姿"),
                            new FitnessGoalDtos.PresetItemView("高位下拉", 2, 12, "控制回放"),
                            new FitnessGoalDtos.PresetItemView("卷腹", 2, 15, "腹部发力"),
                            new FitnessGoalDtos.PresetItemView("跑步机慢跑", 1, 20, "按分钟计，20 分钟中等强度；可快走替代")
                    )),
                    new FitnessGoalDtos.PresetSessionView(3, "减脂入门 · 全身循环 B", "轻重量高次数；有氧按体感调整速度。", List.of(
                            new FitnessGoalDtos.PresetItemView("杠铃深蹲", 2, 12, "轻重量，可改为徒手深蹲"),
                            new FitnessGoalDtos.PresetItemView("上斜哑铃卧推", 2, 12, "轻重量"),
                            new FitnessGoalDtos.PresetItemView("杠铃划船", 2, 12, "轻重量"),
                            new FitnessGoalDtos.PresetItemView("平板支撑", 2, 30, "按秒计，30 秒/组"),
                            new FitnessGoalDtos.PresetItemView("椭圆机", 1, 25, "按分钟计，25 分钟中等强度")
                    )),
                    new FitnessGoalDtos.PresetSessionView(5, "减脂入门 · 全身循环 C", "髋主导动作与上肢；有氧后注意补水。", List.of(
                            new FitnessGoalDtos.PresetItemView("罗马尼亚硬拉", 2, 12, "轻重量"),
                            new FitnessGoalDtos.PresetItemView("哑铃肩推", 2, 12, "坐姿"),
                            new FitnessGoalDtos.PresetItemView("绳索下压", 2, 12, "轻重量"),
                            new FitnessGoalDtos.PresetItemView("侧平举", 2, 12, "小重量"),
                            new FitnessGoalDtos.PresetItemView("跑步机慢跑", 1, 25, "按分钟计，25 分钟中等强度；也可改为快走")
                    ))
            )
    );

    /** 简单锻炼增强体质 */
    private static final FitnessGoalDtos.GoalPresetView GENERAL_FITNESS = new FitnessGoalDtos.GoalPresetView(
            "GENERAL_FITNESS",
            "简单锻炼增强体质",
            "以养成规律运动习惯为目标，用自重和简单器械完成全身锻炼，提升心肺与基础力量。",
            "增强体质入门 · 全身基础三天计划",
            "每周 3 次轻中强度全身训练（隔天进行），每个动作 2 组 × 10–12 次，动作规范优先；另可每天快走 20–30 分钟，逐步达到每周 150 分钟中等强度活动。",
            "每周 3 次 · 每次约 30–40 分钟",
            "依据：WHO 与《中国人群身体活动指南（2021）》建议成人每周 150–300 分钟中等强度有氧活动、每周至少 2 天全身力量练习，并减少久坐；ACSM 2026 强调从 0 到任何形式抗阻训练获益最大，做得到、能坚持的方案最有效。",
            List.of(
                    new FitnessGoalDtos.PresetSessionView(1, "增强体质 · 全身基础 A", "动作简单、强度适中；以能正常说话为有氧强度参考。", List.of(
                            new FitnessGoalDtos.PresetItemView("腿举", 2, 12, "轻中重量"),
                            new FitnessGoalDtos.PresetItemView("俯卧撑", 2, 10, "可跪姿或扶墙"),
                            new FitnessGoalDtos.PresetItemView("高位下拉", 2, 12, "轻中重量"),
                            new FitnessGoalDtos.PresetItemView("卷腹", 2, 12, "缓慢完成"),
                            new FitnessGoalDtos.PresetItemView("跑步机慢跑", 1, 20, "按分钟计，可快走替代")
                    )),
                    new FitnessGoalDtos.PresetSessionView(3, "增强体质 · 全身基础 B", "上下肢与核心均衡；感到不适时立即停下休息。", List.of(
                            new FitnessGoalDtos.PresetItemView("上斜哑铃卧推", 2, 12, "轻重量"),
                            new FitnessGoalDtos.PresetItemView("罗马尼亚硬拉", 2, 10, "轻重量，先学会髋铰链"),
                            new FitnessGoalDtos.PresetItemView("侧平举", 2, 12, "小重量"),
                            new FitnessGoalDtos.PresetItemView("卷腹", 2, 12, "控制节奏"),
                            new FitnessGoalDtos.PresetItemView("椭圆机", 1, 20, "按分钟计，中等强度")
                    )),
                    new FitnessGoalDtos.PresetSessionView(5, "增强体质 · 全身基础 C", "巩固一周习惯；训练后可散步放松。", List.of(
                            new FitnessGoalDtos.PresetItemView("俯卧撑", 2, 10, "可跪姿"),
                            new FitnessGoalDtos.PresetItemView("哑铃肩推", 2, 10, "轻重量"),
                            new FitnessGoalDtos.PresetItemView("杠铃弯举", 2, 12, "轻重量"),
                            new FitnessGoalDtos.PresetItemView("绳索下压", 2, 12, "轻重量"),
                            new FitnessGoalDtos.PresetItemView("跑步机慢跑", 1, 25, "按分钟计，可快走替代")
                    ))
            )
    );

    private static final List<FitnessGoalDtos.GoalPresetView> ALL = List.of(MUSCLE_GAIN, FAT_LOSS, GENERAL_FITNESS);

    /** 全部可选健身目标（按注册引导展示顺序） */
    public static List<FitnessGoalDtos.GoalPresetView> all() {
        return ALL;
    }

    /** 按目标代码查找预设（与接口枚举一致，大小写敏感） */
    public static FitnessGoalDtos.GoalPresetView find(String goal) {
        return ALL.stream().filter(p -> p.goal().equals(goal)).findFirst().orElse(null);
    }
}
