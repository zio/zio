/*
 * Copyright 2021-2024 John A. De Goes and the ZIO Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package zio.internal

import zio.Promise

import java.util.concurrent.atomic.AtomicInteger

/**
 * A fiber waiting in `take` for the next item of a `Queue` or of a subscription
 * to a `Hub`. Another fiber claims it before removing an item for it, so that
 * no item is removed for a fiber that has given up waiting.
 *
 * The fiber that claims a poller must then either complete its promise or
 * `unclaim` it. If `unclaim` returns `false`, it must complete the promise: the
 * waiting fiber gave up after the claim, and waits for it.
 */
private[zio] final class Poller[A](val promise: Promise[Nothing, A]) extends AtomicInteger(Poller.Waiting) {

  /**
   * Called before removing an item for this poller. Returns `false` when the
   * waiting fiber has given up.
   */
  def claim(): Boolean = compareAndSet(Poller.Waiting, Poller.Claimed)

  /**
   * Called when there is no item to hand over after claiming this poller.
   * Returns `false` when the waiting fiber has given up since.
   */
  def unclaim(): Boolean = compareAndSet(Poller.Claimed, Poller.Waiting)

  /**
   * Called by the waiting fiber to give up when no other fiber has claimed this
   * poller. Returns `false` when one has.
   */
  def giveUpUnclaimed(): Boolean = compareAndSet(Poller.Waiting, Poller.GaveUp)

  /**
   * Called by the waiting fiber to give up when another fiber has claimed this
   * poller. Returns `false` when it no longer has.
   */
  def giveUpClaimed(): Boolean = compareAndSet(Poller.Claimed, Poller.GaveUp)

  /**
   * Returns `true` when the waiting fiber has given up. It never waits again
   * after that.
   */
  def hasGivenUp(): Boolean = get() == Poller.GaveUp
}

private object Poller {
  final val Waiting = 0
  final val Claimed = 1
  final val GaveUp  = 2
}
