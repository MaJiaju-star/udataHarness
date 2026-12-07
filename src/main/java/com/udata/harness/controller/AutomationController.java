package com.udata.harness.controller;

import com.udata.harness.service.ScheduledTaskService;
import org.noear.solon.annotation.Body;
import org.noear.solon.annotation.Controller;
import org.noear.solon.annotation.Delete;
import org.noear.solon.annotation.Get;
import org.noear.solon.annotation.Header;
import org.noear.solon.annotation.Inject;
import org.noear.solon.annotation.Mapping;
import org.noear.solon.annotation.Param;
import org.noear.solon.annotation.Post;
import org.noear.solon.core.handle.Result;

import java.util.Map;
import java.util.function.Supplier;

/**
 * 对话定时任务接口（{@code /api/automations}）。
 *
 * <p>任务属于某个对话，执行时沿用该对话的上下文、工作区与工具权限。
 * 数据按 {@code X-User-Id} 归属隔离，由 {@link ScheduledTaskService} 持久化并调度执行；
 * 接口仅负责任务的增删改查、启停、立即执行与停止运行，到点触发在后台进行，
 * 关闭网页后任务仍会执行，但电脑与 Harness 须保持运行。</p>
 *
 * <p>统一错误映射：参数或校验不合法（任务不存在、执行中不可编辑等）返回 400，
 * 调度、模型调用或文件读写等内部失败返回 500。</p>
 */
@Controller
@Mapping("/api/automations")
public class AutomationController {

    /**
     * 负责任务校验、持久化、调度启停与运行管理。
     */
    @Inject
    private ScheduledTaskService tasks;

    /**
     * 查询当前用户在指定对话下的定时任务与执行记录。
     *
     * @param user 当前调用用户（{@code X-User-Id}）
     * @param sessionId 会话 id；任务与记录均按该会话过滤，会话不存在时抛 400
     * @return {@code tasks} 任务列表；{@code runs} 执行记录按时间倒序、最多 50 条且不含执行指令
     */
    @Get
    @Mapping("")
    public Result<Map<String, Object>> list(@Header("X-User-Id") String user,
                                            @Param("sessionId") String sessionId) {
        return action(() -> tasks.list(user, sessionId));
    }

    /**
     * 新建或更新定时任务。
     *
     * <p>携带 {@code id} 更新，否则新建；所属对话不可变更；执行中或等待审批的任务不可编辑；
     * 每位用户最多 100 个任务；名称须 1～80 字符，执行指令须 1～50000 字符。
     * 启用时按调度规则计算 {@code nextRunAt}，暂停时为 0。</p>
     *
     * @param user 当前调用用户
     * @param body 任务配置：{@code sessionId}（必填）、{@code name}、{@code prompt}、
     *              {@code kind}（{@code once}/{@code daily}/{@code weekly}/{@code interval}）、
     *              {@code timezone}（留空默认 {@code Asia/Shanghai}）、{@code at}/{@code time}/
     *              {@code weekday}/{@code intervalMinutes}、{@code model}（留空跟随会话模型）、
     *              {@code enabled}（缺省视为启用）
     * @return 任务 id
     */
    @Post
    @Mapping("")
    public Result<String> save(@Header("X-User-Id") String user,
                               @Body Map<String, Object> body) {
        return action(() -> tasks.save(user, body));
    }

    /**
     * 启用或停用定时任务。
     *
     * <p>启用时重新计算下次执行时间；停用会清除待执行标记，
     * 仅停止后续调度，不影响已开始的执行。会话繁忙或等待审批时任务延后，
     * 同一任务最多保留一次待执行。</p>
     *
     * @param user 当前调用用户
     * @param id 任务 id
     * @param enabled 是否启用
     * @return 无响应数据
     */
    @Post
    @Mapping("/state")
    public Result<Void> state(@Header("X-User-Id") String user,
                              @Param("id") String id,
                              @Param("enabled") boolean enabled) {
        return action(() -> {
            tasks.enabled(user, id, enabled);
            return null;
        });
    }

    /**
     * 立即执行一次定时任务，不等待下一次调度时间。
     *
     * <p>任务已排队或正在执行时返回 400；同一对话有其他执行进行中时会延后。
     * 执行记录的 {@code trigger} 标记为 {@code manual}；单次任务手动执行后不会自动停用。</p>
     *
     * @param user 当前调用用户
     * @param id 任务 id
     * @return 无响应数据
     */
    @Post
    @Mapping("/run")
    public Result<Void> run(@Header("X-User-Id") String user,
                            @Param("id") String id) {
        return action(() -> {
            tasks.runNow(user, id);
            return null;
        });
    }

    /**
     * 请求停止一次正在运行的执行。
     *
     * <p>仅 {@code running} 状态可停止，停止后记为 {@code cancelled}；
     * 等待审批的执行请返回对话处理。记录不存在或不在运行中返回 400。</p>
     *
     * @param user 当前调用用户
     * @param runId 执行记录 id
     * @return 无响应数据
     */
    @Post
    @Mapping("/stop")
    public Result<Void> stop(@Header("X-User-Id") String user,
                             @Param("runId") String runId) {
        return action(() -> {
            tasks.stop(user, runId);
            return null;
        });
    }

    /**
     * 删除定时任务；已产生的执行记录仍会保留（列表中最多返回 50 条）。
     *
     * <p>执行中或等待审批的任务需先停止或处理完审批，否则返回 400。</p>
     *
     * @param user 当前调用用户
     * @param id 任务 id
     * @return 无响应数据
     */
    @Delete
    @Mapping("")
    public Result<Void> remove(@Header("X-User-Id") String user,
                               @Param("id") String id) {
        return action(() -> {
            tasks.remove(user, id);
            return null;
        });
    }

    /**
     * 统一错误映射：参数或校验不合法返回 400，
     * 定时任务调度与持久化等内部失败返回 500。
     *
     * @param action 实际业务逻辑
     * @param <T> 响应数据类型
     * @return 包装后的处理结果
     */
    private <T> Result<T> action(Supplier<T> action) {
        try {
            return Result.succeed(action.get());
        } catch (IllegalArgumentException e) {
            return Result.failure(400, e.getMessage());
        } catch (IllegalStateException e) {
            return Result.failure(500, "定时任务处理失败，请检查配置、模型和文件权限");
        }
    }
}
