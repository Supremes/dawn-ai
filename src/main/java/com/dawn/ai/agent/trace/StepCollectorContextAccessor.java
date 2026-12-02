package com.dawn.ai.agent.trace;

import io.micrometer.context.ThreadLocalAccessor;

/**
 * 把 Micrometer context propagation 和 {@link StepCollector} 桥接起来。
 *
 * <p>本 accessor 注册在 Micrometer 全局 {@code ContextRegistry} 里（见
 * {@link com.dawn.ai.config.AgentConfig#enableReactorContextPropagation()}），不专属于 Reactor。
 * 读这个 registry 的地方都会用到它：
 * <ul>
 *   <li>Reactor 自动传播：订阅时把当前 {@link StepCollectorContext} 捕获进 Reactor Context，
 *       在 JDK HttpClient worker、{@code boundedElastic} 等线程上执行 operator 前恢复。</li>
 *   <li>{@link com.dawn.ai.config.SessionAwareExecutor}：提交任务时拍快照，
 *       在 {@code ragRetrievalExecutor} 的 worker 上恢复。</li>
 * </ul>
 * 没有读 registry 的线程池（如 {@code subAgentExecutor}、{@code @Async}）不会带上它。
 *
 * <p>因为 {@link StepCollectorContext} 是共享的可变对象（不是副本），
 * 同一请求上的所有线程共用同一套计数器、步骤列表和去重集合，
 * 从而解决了裸 ThreadLocal 固有的跨线程隔离问题。
 */
public class StepCollectorContextAccessor implements ThreadLocalAccessor<StepCollectorContext> {

    /** 注册表 key，在所有已注册的 accessor 中必须唯一。 */
    public static final String KEY = "dawn.ai.stepCollector";

    @Override
    public Object key() {
        return KEY;
    }

    @Override
    public StepCollectorContext getValue() {
        return StepCollector.currentContext();
    }

    @Override
    public void setValue(StepCollectorContext value) {
        StepCollector.setContext(value);
    }

    /** 离开传播作用域时调用（Reactor 或 ContextSnapshot 的 scope 关闭），用于清理 ThreadLocal。 */
    @Override
    public void setValue() {
        StepCollector.clearContext();
    }
}
