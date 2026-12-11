/*
 * Copyright (c) 2026 Consensys Incorporated. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with
 * the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on
 * an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations under the License.
 */

package tech.pegasys.teku.networking.eth2.gossip.waggle;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;
import tech.pegasys.teku.infrastructure.async.ExceptionThrowingSupplier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.eventthread.AsyncRunnerEventThread;
import tech.pegasys.teku.infrastructure.async.eventthread.EventThread;

/**
 * An event thread that takes tasks the way {@link AsyncRunnerEventThread} does in production: a
 * task from another thread waits in a queue of a fixed size, and one handed over while the queue is
 * full is refused. A task handed over by the event thread itself runs at once.
 *
 * <p>The tasks run on the thread of the test: right away, or once the test says so while the event
 * thread is {@link #setBusy busy}, as when it is behind.
 *
 * <p>What a task reports as an uncaught exception of the event thread is kept, and the first of it
 * is thrown once the tasks that wait have run: so a tracker whose event fails does fail its test,
 * unless the test expects it.
 */
class BoundedEventThread implements EventThread {
  private final int capacity;
  private final Deque<Runnable> tasks = new ArrayDeque<>();
  private final List<Throwable> reported = new ArrayList<>();
  private boolean busy;
  private boolean running;
  private boolean refusing;
  private int refused;

  BoundedEventThread(final int capacity) {
    this.capacity = capacity;
  }

  /** While busy, the tasks handed over wait. Once no longer busy, the ones that wait are run. */
  void setBusy(final boolean busy) {
    this.busy = busy;
    runPendingTasks();
  }

  /** While refusing, every task handed over is refused, whatever room the queue has. */
  void setRefusing(final boolean refusing) {
    this.refusing = refusing;
  }

  /** The tasks refused so far. */
  int getRefused() {
    return refused;
  }

  /** What the tasks reported as uncaught exceptions of the event thread, in order. */
  List<Throwable> getReported() {
    return reported;
  }

  void runPendingTasks() {
    if (busy || running) {
      return;
    }
    final int reportedBefore = reported.size();
    final Thread thread = Thread.currentThread();
    final Thread.UncaughtExceptionHandler handler = thread.getUncaughtExceptionHandler();
    thread.setUncaughtExceptionHandler((__, failure) -> reported.add(failure));
    running = true;
    try {
      while (!tasks.isEmpty()) {
        tasks.remove().run();
      }
    } finally {
      running = false;
      thread.setUncaughtExceptionHandler(handler);
    }
    if (reported.size() > reportedBefore) {
      throwUnchecked(reported.get(reportedBefore));
    }
  }

  private static void throwUnchecked(final Throwable failure) {
    if (failure instanceof Error error) {
      throw error;
    }
    throw failure instanceof RuntimeException exception
        ? exception
        : new IllegalStateException(failure);
  }

  private boolean submit(final Runnable task) {
    if (refusing || tasks.size() >= capacity) {
      refused++;
      return false;
    }
    tasks.add(task);
    return true;
  }

  @Override
  public void checkOnEventThread() {}

  @Override
  public void start() {}

  @Override
  public void stop() {}

  /**
   * A task that is refused is lost. Production also reports it to the uncaught exception handler of
   * the thread that handed it over, which logs an error: that is left out here.
   */
  @Override
  public void execute(final Runnable task) {
    if (running) {
      task.run();
      return;
    }
    submit(task);
    runPendingTasks();
  }

  @Override
  public void executeLater(final Runnable task) {
    submit(task);
  }

  /** The future of a task that is refused fails, as in production. */
  @Override
  public <T> SafeFuture<T> execute(final ExceptionThrowingSupplier<T> callable) {
    if (running) {
      return SafeFuture.of(callable);
    }
    final SafeFuture<T> result = new SafeFuture<>();
    if (!submit(() -> SafeFuture.of(callable).propagateTo(result))) {
      return SafeFuture.failedFuture(new RejectedExecutionException("The queue is full"));
    }
    runPendingTasks();
    return result;
  }

  @Override
  public <T> SafeFuture<T> executeFuture(final Supplier<SafeFuture<T>> callable) {
    throw new UnsupportedOperationException();
  }
}
