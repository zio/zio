package zio.internal.macros

import zio.ZIOBaseSpec
import zio.test._

import scala.collection.mutable.ListBuffer

object LayerBuilderSpec extends ZIOBaseSpec {

  private final case class Layer(in: List[String], out: List[String], code: String)

  /**
   * Builds `target` and returns the warnings. As on Scala 2, the layers of the
   * remainder types are all printed as `ZLayer.environment`.
   */
  private def warnings(target: String, remainder: List[String], layers: Layer*): List[String] = {
    val reported = ListBuffer.empty[String]
    LayerBuilder[String, Layer](
      target0 = List(target),
      remainder = RemainderMethod.Provided(remainder),
      providedLayers0 = layers.toList,
      layerToDebug = PartialFunction.empty,
      sideEffectType = "Unit",
      anyType = "Any",
      typeEquals = _ == _,
      foldTree = _ => Layer(Nil, Nil, "result"),
      method = ProvideMethod.ProvideSome,
      exprToNode = layer => Node(layer.in, layer.out, layer),
      typeToNode = tpe => Node(Nil, List(tpe), Layer(Nil, List(tpe), "ZLayer.environment")),
      showExpr = _.code,
      showType = identity,
      reportWarn = message => reported += message,
      reportError = message => throw new AssertionError(message)
    ).build
    reported.toList
  }

  private val positive = Layer(List("Int"), List("Boolean"), "positive")

  def spec = suite("LayerBuilderSpec")(
    test("warns about a remainder type that is not needed when another one is") {
      val result = warnings("Boolean", List("Int", "String"), positive)
      assertTrue(result.size == 1, result.head.contains("String"), !result.head.contains("Int"))
    },
    test("doesn't warn when all remainder types are needed") {
      val both   = Layer(List("Int", "String"), List("Boolean"), "both")
      val result = warnings("Boolean", List("Int", "String"), both)
      assertTrue(result.isEmpty)
    }
  )
}
