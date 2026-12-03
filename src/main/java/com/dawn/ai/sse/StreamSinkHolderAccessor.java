package com.dawn.ai.sse;

import io.micrometer.context.ThreadLocalAccessor;

import java.util.function.Consumer;

public class StreamSinkHolderAccessor implements ThreadLocalAccessor<Consumer<ChatStreamEvent>> {
    public static final String KEY = "dawn.ai.streamSink";

    @Override
    public Object key() {
        return KEY;
    }

    @Override
    public Consumer<ChatStreamEvent> getValue() {
        return StreamSinkHolder.get();
    }

    @Override
    public void setValue(Consumer<ChatStreamEvent> value) {
        StreamSinkHolder.set(value);
    }

    @Override
    public void setValue() {
        StreamSinkHolder.clear();
    }
}
