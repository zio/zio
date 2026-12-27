package zio.internal.macros

import zio.internal.macros.LayerTree.{ComposeH, ComposeV, Defs, Empty, Ref, Value}
import scala.collection.mutable

sealed abstract class LayerTree[+A] extends Product with Serializable { self =>

  def >>>[A1 >: A](that: LayerTree[A1]): LayerTree[A1] =
    if (self eq Empty) that else if (that eq Empty) self else ComposeV(self, that)

  def ++[A1 >: A](that: LayerTree[A1]): LayerTree[A1] =
    if (self eq Empty) that else if (that eq Empty) self else ComposeH(self, that)

  /**
   * Folds over the logical tree: a `Ref` folds to the result of the sub-graph
   * it refers to. Each shared sub-graph is folded once and its result is
   * reused, so the number of calls is linear in the size of the graph and not
   * in the number of paths through it.
   */
  def fold[B](z: B, value: A => B, composeH: (B, B) => B, composeV: (B, B) => B): B = {
    val results = mutable.Map.empty[Int, B]
    sharedDefs.foreach { case (id, tree) =>
      results += (id -> tree.foldRefs(z, value, composeH, composeV, results))
    }
    foldRefs(z, value, composeH, composeV, results)
  }

  /**
   * Folds over the tree without entering the shared sub-graphs: every [[Ref]]
   * is folded with `ref`. Code generation uses this to refer to a shared
   * sub-graph by name. It must bind the [[sharedDefs]] first, in order.
   */
  def foldRefs[B](
    z: B,
    value: A => B,
    composeH: (B, B) => B,
    composeV: (B, B) => B,
    ref: Int => B
  ): B = {
    def loop(tree: LayerTree[A]): B = tree match {
      case Empty                 => z
      case Value(value0)         => value(value0)
      case ComposeH(left, right) => composeH(loop(left), loop(right))
      case ComposeV(left, right) => composeV(loop(left), loop(right))
      case Ref(id)               => ref(id)
      case Defs(_, body)         => loop(body)
    }

    loop(self)
  }

  /**
   * The definitions of the shared sub-graphs, in the order they must be bound:
   * each one refers only to earlier ones.
   */
  def sharedDefs: List[(Int, LayerTree[A])] = self match {
    case Defs(defs, _) => defs
    case _             => Nil
  }

  def map[B](f: A => B): LayerTree[B] = self match {
    case Empty                 => Empty
    case Value(value0)         => Value(f(value0))
    case ComposeH(left, right) => ComposeH(left.map(f), right.map(f))
    case ComposeV(left, right) => ComposeV(left.map(f), right.map(f))
    case Ref(id)               => Ref(id)
    case Defs(defs, body) =>
      Defs(defs.map { case (id, tree) => id -> tree.map(f) }, body.map(f))
  }

  def toSet[A1 >: A]: Set[A1] = fold[Set[A1]](Set.empty[A1], Set(_), _ ++ _, _ ++ _)

  def toList: List[A] =
    fold[mutable.LinkedHashSet[A]](mutable.LinkedHashSet.empty[A], mutable.LinkedHashSet(_), _ ++ _, _ ++ _).toList
}

object LayerTree {
  def succeed[A](value: A): LayerTree[A] = Value(value)
  def empty: LayerTree[Nothing]          = Empty

  /**
   * Attaches the definitions of the shared sub-graphs referenced by `tree`.
   * `defs` must be ordered so that each definition only refers to earlier ones.
   */
  def withSharedDefs[A](tree: LayerTree[A], defs: List[(Int, LayerTree[A])]): LayerTree[A] =
    if (defs.isEmpty) tree else Defs(defs, tree)

  case object Empty                                                      extends LayerTree[Nothing]
  final case class Value[+A](value: A)                                   extends LayerTree[A]
  final case class ComposeH[+A](left: LayerTree[A], right: LayerTree[A]) extends LayerTree[A]
  final case class ComposeV[+A](left: LayerTree[A], right: LayerTree[A]) extends LayerTree[A]

  /**
   * Carries the definitions of every shared sub-graph alongside the tree that
   * uses them. See [[LayerTree.sharedDefs]].
   */
  final case class Defs[+A](defs: List[(Int, LayerTree[A])], body: LayerTree[A]) extends LayerTree[A]

  /**
   * A reference to the shared sub-graph with this `id`. See [[Defs]].
   */
  final case class Ref(id: Int) extends LayerTree[Nothing]

  implicit final class LayerComposeIterableOps[A](private val self: Iterable[LayerTree[A]]) extends AnyVal {
    def combineHorizontally: LayerTree[A] = self.foldLeft[LayerTree[A]](Empty)(_ ++ _)
  }
}
