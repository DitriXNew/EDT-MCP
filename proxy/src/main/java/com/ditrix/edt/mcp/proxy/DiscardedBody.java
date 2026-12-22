/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

/**
 * The body of an answer whose status is all that matters: normally none. The first bytes of one, or its silence for a
 * given time, end the answer and drop its connection; an empty body leaves the connection for the next request. The
 * JDK's own {@link HttpResponse.BodyHandlers#discarding()} waits for the end of the body, and the request's timeout
 * ends with the headers: a peer that stalls in between would be waited for without a bound.
 */
final class DiscardedBody implements HttpResponse.BodySubscriber<Void>
{
    private final CompletableFuture<Void> ended = new CompletableFuture<>();
    private final long maxMillis;

    private DiscardedBody(long maxMillis)
    {
        this.maxMillis = maxMillis;
    }

    /** @return the handler; an answer whose body stays silent is over {@code maxMillis} after its headers */
    static HttpResponse.BodyHandler<Void> within(long maxMillis)
    {
        return info -> new DiscardedBody(maxMillis);
    }

    @Override
    public CompletionStage<Void> getBody()
    {
        return ended;
    }

    @Override
    public void onSubscribe(Flow.Subscription subscription)
    {
        // After the end of the body a cancel does nothing. The timer goes with the first completion.
        ended.whenComplete((nothing, failure) -> subscription.cancel());
        ended.completeOnTimeout(null, maxMillis, TimeUnit.MILLISECONDS);
        subscription.request(1);
    }

    @Override
    public void onNext(List<ByteBuffer> part)
    {
        ended.complete(null);
    }

    @Override
    public void onError(Throwable failure)
    {
        // The status was read already.
        ended.complete(null);
    }

    @Override
    public void onComplete()
    {
        ended.complete(null);
    }
}
