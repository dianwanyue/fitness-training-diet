package com.g13.ftdms.controller;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * 后端管理页面入口：把 {@code /admin} 与 {@code /admin/} 转发到静态页面
 * {@code static/admin/index.html}（AI 模型服务管理，仅管理员登录后可用）。
 *
 * <p>该页面只由后端直接提供，不接入移动端 App，也不出现在任何用户端导航中；
 * 页面内的所有数据接口仍走 {@code /api/v1/**} 的 JWT 与 ADMIN 角色校验。</p>
 */
@Controller
public class AdminConsoleController {

    @GetMapping({"/admin", "/admin/"})
    public String adminIndex() {
        return "forward:/admin/index.html";
    }
}
