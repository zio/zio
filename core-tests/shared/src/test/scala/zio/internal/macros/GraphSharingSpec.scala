package zio.internal.macros

import zio.ZIOBaseSpec
import zio.test._

/**
 * Regression tests for https://github.com/zio/zio/issues/11053.
 *
 * `Graph.buildNode` used to expand the dependency DAG into a tree, with one
 * copy of a node's whole sub-graph for every path that reached it. That is
 * exponential in the number of layers. These tests check that the tree, and the
 * work done to fold it, is linear in the size of the graph. `LayerSharingSpec`
 * checks the code that the macros generate from it.
 */
object GraphSharingSpec extends ZIOBaseSpec {

  /**
   * A chain of `n` layers where layer `i` depends on `i - 1` and `i - 2`. The
   * number of paths from the root to the leaves grows like the Fibonacci
   * sequence, while the graph has only `n` nodes.
   */
  private def diamondChain(n: Int): Graph[String, String] = {
    val nodes = (0 until n).toList.map { i =>
      val inputs = List(i - 1, i - 2).filter(_ >= 0).map(j => s"T$j")
      Node(inputs, List(s"T$i"), s"layer$i")
    }
    Graph(nodes, (a: String, b: String) => a == b, (_: String) => None)
  }

  /**
   * Builds the complete tree as `LayerBuilder` does, definitions included.
   */
  private def build(graph: Graph[String, String], outputs: String*): LayerTree[String] =
    graph.buildComplete(outputs.toList) match {
      case Left(errors) => throw new AssertionError(s"failed to build: $errors")
      case Right(tree)  => LayerTree.withSharedDefs(tree, graph.sharedSubTrees)
    }

  /**
   * The layers in the emitted tree, where each shared sub-graph counts once.
   */
  private def emitted(tree: LayerTree[String]): List[String] =
    (tree.sharedDefs.map(_._2) :+ tree).flatMap {
      _.foldRefs[List[String]](Nil, List(_), _ ++ _, _ ++ _, _ => Nil)
    }

  def spec = suite("GraphSharingSpec")(
    test("shares sub-graphs reachable by multiple paths") {
      // T3 depends on T2 and T1, and T2 also depends on T1. `layer0` has no
      // inputs, so it is a leaf. Leaves are not shared: both T1 and T2 use it.
      val values = emitted(build(diamondChain(4), "T3"))
      assertTrue(values.sorted == List("layer0", "layer0", "layer1", "layer2", "layer3"))
    },
    test("merges two uses of one node") {
      val graph = Graph[String, String](
        List(Node(Nil, List("A"), "a"), Node(List("A"), List("B", "C"), "bc")),
        _ == _,
        _ => None
      )
      val tree = build(graph, "B", "C")
      assertTrue(tree == LayerTree.Defs(tree.sharedDefs, LayerTree.Ref(0)))
    },
    test("tree size stays linear in the number of layers") {
      // This chain has 317,810 paths. `n` is modest on purpose: a larger chain
      // would make a regression hang here instead of fail.
      val n    = 26
      val size = emitted(build(diamondChain(n), s"T${n - 1}")).size
      assertTrue(size >= n, size <= 2 * n)
    },
    test("fold visits each shared sub-graph once") {
      val n      = 26
      var visits = 0
      val layers = build(diamondChain(n), s"T${n - 1}").fold[Set[String]](
        Set.empty,
        value => { visits += 1; Set(value) },
        _ ++ _,
        _ ++ _
      )
      assertTrue(layers == (0 until n).map(i => s"layer$i").toSet, visits <= 2 * n)
    },
    test("fold gives the same result as the expanded tree") {
      val rendered = build(diamondChain(4), "T3").fold[String]("", identity, (l, r) => s"($l+$r)", (l, r) => s"$l>$r")
      assertTrue(rendered == "((layer0>layer1+layer0)>layer2+layer0>layer1)>layer3")
    }
  )
}
