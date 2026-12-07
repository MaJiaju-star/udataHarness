package com.udata.harness.controller;

import org.noear.solon.annotation.Controller;
import org.noear.solon.annotation.Get;
import org.noear.solon.annotation.Mapping;
import org.noear.solon.core.handle.Result;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 健康检查与客户端连接探测接口。
 *
 * <p>本控制器只返回固定的静态元信息，不读取本地文件、不触发引擎创建，
 * 也不会产生任何模型调用，因此可以被客户端（浏览器、IDEA 插件、桌面版）
 * 在建立连接前无条件调用，用于探测后端是否存活及协商基础协议。</p>
 *
 * <p>接口设计约束：</p>
 * <ul>
 *   <li>保持只读 GET，且响应结构稳定，便于旧客户端长期兼容；</li>
 *   <li>新增字段应追加，不修改或移除已有字段；</li>
 *   <li>需要破坏性变更协议时递增 {@code protocolVersion}。</li>
 * </ul>
 *
 * @see <a href="docs/idea-integration.md">Web 与 IDEA 双客户端集成</a>
 */
@Controller
public class HealthController {

    /**
     * 查询服务健康状态与基础协议元信息。
     *
     * <p>响应数据包含：</p>
     * <ul>
     *   <li>{@code name} —— 应用名称，固定为 {@code "UData Harness"}；</li>
     *   <li>{@code protocolVersion} —— 客户端接口协议版本，当前为 {@code 1}，
     *       用于标识本接口及依赖的请求约定；</li>
     *   <li>{@code workspaceHeader} —— 指定工作区的请求头名称，
     *       固定为 {@code "X-Workspace-Id"}，客户端在请求中携带该头可为本次
     *       请求选择工作区，不携带时使用用户默认激活的工作区。</li>
     * </ul>
     *
     * <p>该接口无鉴权语义，也不校验 {@code X-User-Id}；生产环境的连通性探测
     * 与实际业务调用均需由网关完成认证与限流。</p>
     *
     * @return 包含上述元信息的成功结果，永远不返回错误体或异常
     */
    @Get
    @Mapping("/api/health")
    public Result<Map<String, Object>> health() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("name", "UData Harness");
        data.put("protocolVersion", 1);
        data.put("workspaceHeader", "X-Workspace-Id");
        return Result.succeed(data);
    }
}
