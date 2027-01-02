/*
 * Copyright 2023-2024 John A. De Goes and the ZIO Contributors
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

package zio.macros

import zio._
import zio.test._

@scala.annotation.experimental
object ServiceReloaderSpec extends ZIOSpecDefault {

  def spec = suite("ServiceReloader")(
    test("registering a service type again replaces the service") {
      trait Bar { def bar: UIO[String] }
      for {
        events <- Ref.make(Chunk.empty[String])
        builds <- Ref.make(0)
        layer = (name: String) =>
                  ZLayer.scoped {
                    ZIO.acquireRelease(
                      events.update(_ :+ s"acquire $name") *>
                        builds.updateAndGet(_ + 1).map(n => new Bar { def bar = ZIO.succeed(s"$name$n") })
                    )(_ => events.update(_ :+ s"release $name"))
                  }
        first       <- ServiceReloader.register[Bar](layer("a"))
        second      <- ServiceReloader.register[Bar](layer("b"))
        firstName   <- first.bar
        secondName  <- second.bar
        _           <- ServiceReloader.reload[Bar]
        reloaded    <- second.bar
        firstReload <- first.bar
        result      <- events.get
      } yield assertTrue(
        firstName == "b2",
        secondName == "b2",
        reloaded == "b3",
        firstReload == "b3",
        result == Chunk("acquire a", "release a", "acquire b", "release b", "acquire b")
      )
    },
    test("reload") {
      trait Foo { def foo: UIO[Int] }
      for {
        ref <- Ref.make(0)
        layer: ULayer[Foo] = ZLayer {
                               for {
                                 i <- ref.updateAndGet(_ + 1)
                               } yield new Foo { def foo = ZIO.succeed(i) }
                             }
        service <- ServiceReloader.register[Foo](layer)
        res1    <- service.foo
        _       <- ServiceReloader.reload[Foo]
        res2    <- service.foo
      } yield assertTrue(res1 == 1 && res2 == 2)
    }
  ).provide(ServiceReloader.live)
}
