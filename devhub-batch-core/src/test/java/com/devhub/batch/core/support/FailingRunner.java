package com.devhub.batch.core.support;

import com.devhub.batch.core.Runner;

/** Batch that always fails — used to verify one-shot run outcomes. */
public class FailingRunner extends Runner {

    @Override
    public void run() {
        throw new IllegalStateException("simulated failure");
    }
}
