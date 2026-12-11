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
import java.util.Deque;
import java.util.function.Supplier;
import tech.pegasys.teku.infrastructure.async.ExceptionThrowingSupplier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.eventthread.AsyncRunnerEventThread;
import tech.pegasys.teku.infrastructure.async.eventthread.EventThread;

/**
 * An event thread that takes tasks the way {@link AsyncRunnerEventThread} does in production: a
 * task from another thread waits in a queue of a fixed size, and one handed over while the queue is
 * full is refused, which the thread that handed it over is not told. A task handed over by the
 * event thread itself runs at once.
 *
 * <p>The tasks run on the thread of the test: right away, or once the test says so while the event
 * thread is {@link #setBusy busy}, as when it is behind.
 */
class BoundedEventThread implements EventThread {
  private final int capacity;
  private final Deque<Runnable> tasks = new ArrayDeque<>();
  private boolean busy;
  private boolean running;
  private int refused;

  BoundedEventThread(final int capacity) {
    this.capacity = capacity;
  }

  /** While busy, the tasks handed over wait. Once no longer busy, the ones that wait are run. */
  void setBusy(final boolean busy) {
    this.busy = busy;
    runPendingTasks();
  }

  /** The tasks refused so far, as the queue was full. */
  int getRefused() {
    return refused;
  }

  int getQueued() {
    return tasks.size();
  }

  void runPendingTasks() {
    if (busy || running) {
      return;
    }
    running = true;
    try {
      while (!tasks.isEmpty()) {
        tasks.remove().run();
      }
    } finally {
      running = false;
    }
  }

  private void submit(final Runnable task) {
    if (tasks.size() >= capacity) {
      refused++;
      return;
    }
    tasks.add(task);
  }

  @Override
  public void checkOnEventThread() {}

  @Override
  public void start() {}

  @Override
  public void stop() {}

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

  @Override
  public <T> SafeFuture<T> execute(final ExceptionThrowingSupplier<T> callable) {
    throw new UnsupportedOperationException();
  }

  @Override
  public <T> SafeFuture<T> executeFuture(final Supplier<SafeFuture<T>> callable) {
    throw new UnsupportedOperationException();
  }
}
