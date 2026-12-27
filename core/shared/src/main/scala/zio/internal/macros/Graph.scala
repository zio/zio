package zio.internal.macros

import zio.internal.macros.LayerTree._

import scala.collection.mutable

final case class Graph[Key, A](
  nodes: List[Node[Key, A]],
  keyEquals: (Key, Key) => Boolean,
  unknownLayerFactory: Key => Option[Node[Key, A]]
) {

  def buildComplete(outputs: List[Key]): Either[::[GraphError[Key, A]], LayerTree[A]] =
    forEach(outputs) { output =>
      getNodeWithOutput[GraphError[Key, A]](output, error = GraphError.MissingTopLevelDependency(output))
        .flatMap(node => buildNode(node, Set(node)))
    }
      .map(_.distinct.combineHorizontally)

  def buildNodes(nodes: List[Node[Key, A]]): Either[::[GraphError[Key, A]], LayerTree[A]] =
    forEach(nodes)(buildNode).map(_.combineHorizontally)

  private def buildNode(node: Node[Key, A]): Either[::[GraphError[Key, A]], LayerTree[A]] =
    forEach(node.inputs) { output =>
      getNodeWithOutput[GraphError[Key, A]](output, error = GraphError.missingTransitiveDependency(node, output))
        .flatMap(node => buildNode(node, Set(node)))
    }
      .map(_.distinct.combineHorizontally)
      .map(_ >>> LayerTree.succeed(node.value))

  def map[B](f: A => B): Graph[Key, B] =
    Graph(nodes.map(_.map(f)), keyEquals, unknownLayerFactory(_).map(_.map(f)))

  private val nodeWithOutputCache = new java.util.HashMap[Key, Option[Node[Key, A]]]

  private def getNodeWithOutput[E](output: Key, error: => E): Either[::[E], Node[Key, A]] =
    nodeWithOutputCache.computeIfAbsent(output, findNodeWithOutput).toRight(::(error, Nil))

  private def findNodeWithOutput(output: Key): Option[Node[Key, A]] =
    nodes.find(_.outputs.exists(keyEquals(_, output))).orElse(unknownLayerFactory(output))

  /**
   * The id of the shared sub-graph of each node that has already been built. A
   * node reachable by many paths through the dependency DAG is defined once,
   * and every use of it is a `Ref`.
   *
   * Without this the emitted `LayerTree` has one leaf per distinct path through
   * the graph, which is exponential in the number of layers.
   *
   * Keyed by identity because `nodes` holds one instance per provided layer.
   */
  private val treeCache  = new java.util.IdentityHashMap[Node[Key, A], Integer]
  private var nextTreeId = 0

  /**
   * Definitions of the shared sub-graphs, in the order they were built: a
   * sub-graph is always preceded by every sub-graph it references. A tree built
   * by this graph holds only `Ref`s to them, so attach them to it with
   * `LayerTree.withSharedDefs`.
   */
  private val sharedDefs = mutable.ListBuffer.empty[(Int, LayerTree[A])]

  def sharedSubTrees: List[(Int, LayerTree[A])] = sharedDefs.toList

  private def buildNode(
    node: Node[Key, A],
    seen: Set[Node[Key, A]]
  ): Either[::[GraphError[Key, A]], LayerTree[A]] =
    treeCache.get(node) match {
      case null =>
        forEach(node.inputs) { input =>
          for {
            out    <- getNodeWithOutput(input, error = GraphError.missingTransitiveDependency(node, input))
            _      <- assertNonCircularDependency(node, seen, out)
            result <- buildNode(out, seen + out)
          } yield result
        }.map { children =>
          val body = children.distinct.combineHorizontally >>> LayerTree.succeed(node.value)
          // Leaves stay inline. An emitter must be able to tell a layer written by
          // the user, whose output it prunes to its static type, from a composed
          // sub-graph, whose output it does not prune. A `Ref` hides which one it
          // is, so a shared leaf would lose its pruning.
          if (node.inputs.isEmpty) body
          else {
            val id = nextTreeId
            nextTreeId += 1
            treeCache.put(node, id)
            sharedDefs += (id -> body)
            // The first use is a `Ref` like every later one, so that `distinct`
            // merges two uses of the same node.
            LayerTree.Ref(id)
          }
        }
      case id => Right(LayerTree.Ref(id.intValue))
    }

  private def assertNonCircularDependency(
    node: Node[Key, A],
    seen: Set[Node[Key, A]],
    dependency: Node[Key, A]
  ): Either[::[GraphError[Key, A]], Unit] =
    if (seen(dependency))
      Left(::(GraphError.CircularDependency(node, dependency, seen.size), Nil))
    else
      Right(())

  private def forEach[B, C](
    list: List[B]
  )(f: B => Either[::[GraphError[Key, A]], C]): Either[::[GraphError[Key, A]], List[C]] =
    list.foldRight[Either[::[GraphError[Key, A]], List[C]]](Right(List.empty)) { (a, b) =>
      (f(a), b) match {
        case (Left(::(e, es)), Left(e1s)) => Left(::(e, es ++ e1s))
        case (Left(es), _)                => Left(es)
        case (_, Left(es))                => Left(es)
        case (Right(a), Right(b))         => Right(a +: b)
      }
    }
}
