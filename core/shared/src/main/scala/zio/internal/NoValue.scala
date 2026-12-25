/*
 * Copyright 2017-2024 John A. De Goes and the ZIO Contributors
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

/**
 * Marks the absence of a value in a variable that otherwise holds a user value,
 * such as the state of a loop before its first element, without wrapping each
 * value in an `Option`.
 *
 * `null` cannot play this role, because a user value can be `null`. No user
 * value can be this object, so compare with `eq NoValue` (after casting the
 * variable to `AnyRef`), never with `==`, which would call a user `equals`.
 */
private[zio] object NoValue
