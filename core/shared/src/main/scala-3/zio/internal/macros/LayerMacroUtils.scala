package zio.internal.macros

import zio._
import scala.quoted._
import scala.compiletime._
import zio.internal.ansi.AnsiStringOps
import zio.internal.macros.StringUtils.StringOps
import zio.internal.stacktracer.Tracer

private[zio] object LayerMacroUtils {
  type LayerExpr[E] = Expr[ZLayer[_, E, _]]

  // The generated code composes layers with the three methods below. They take and return layers whose
  // types are erased to `Any`: with the real types, the compiler would simplify an ever growing
  // intersection type at every step, which is slow when there are many layers. `typeOfTree` computes and
  // checks the real types instead. The casts are in here to keep the generated code small.

  def zipPruned[E, O](lhs: ZLayer[_, E, _], rhs: => ZLayer[_, E, _])(tag: EnvironmentTag[O]): ZLayer[Any, E, Any] =
    lhs.asInstanceOf[ZLayer[Any, E, Any]].++[E, Any, Any, O](rhs.asInstanceOf[ZLayer[Any, E, O]])(tag)

  def zipAll[E](lhs: ZLayer[_, E, _], rhs: => ZLayer[_, E, _]): ZLayer[Any, E, Any] =
    lhs.asInstanceOf[ZLayer[Any, E, Any]] +!+ rhs.asInstanceOf[ZLayer[Any, E, Any]]

  def feed[E](lhs: ZLayer[_, E, _], rhs: ZLayer[_, E, _])(using Trace): ZLayer[Any, E, Any] =
    lhs.asInstanceOf[ZLayer[Any, E, Any]] >>> rhs.asInstanceOf[ZLayer[Any, E, Any]]

  // No longer used by the macros, but code compiled with an earlier version of ZIO calls it
  def composeLayer[R1, E, O1, O2](
    lhs: ZLayer[R1, E, O1],
    rhs: ZLayer[O1, E, O2]
  )(using Trace): ZLayer[R1, E, O2] =
    lhs >>> rhs

  def constructStaticLayer[R0: Type, R: Type, E: Type](using Quotes)(
    layers: Seq[LayerExpr[E]],
    provideMethod: ProvideMethod
  ): Expr[ZLayer[R0, E, R]] = {
    import quotes.reflect._

    constructTypelessLayer[R0, R, E](layers, provideMethod, false).asExprOf[ZLayer[R0, E, R]]
  }

  def constructStaticSomeLayer[R0: Type, R: Type, E: Type](using Quotes)(
    layers: Seq[LayerExpr[E]],
    provideMethod: ProvideMethod
  ): Expr[ZLayer[R0, E, _]] = {
    import quotes.reflect._

    constructTypelessLayer[R0, R, E](layers, provideMethod, false).asExprOf[ZLayer[R0, E, _]]
  }

  def constructDynamicLayer[R: Type, E: Type](using Quotes)(
    layers: Seq[LayerExpr[E]],
    provideMethod: ProvideMethod
  ): Expr[ZLayer[_, E, R]] = {
    import quotes.reflect._

    constructTypelessLayer[Nothing, R, E](layers, provideMethod, true).asExprOf[ZLayer[_, E, R]]
  }

  private def constructTypelessLayer[R0: Type, R: Type, E: Type](using Quotes)(
    layers: Seq[LayerExpr[E]],
    provideMethod: ProvideMethod,
    inferRemainder: Boolean
  ): Expr[ZLayer[_, _, _]] = {
    import quotes.reflect._

    def renderExpr[A](expr: Expr[A]): String =
      scala.util.Try(expr.asTerm.pos.sourceCode).toOption.flatten.getOrElse(expr.show)

    def getNode(layer: LayerExpr[E]): Node[TypeRepr, LayerExpr[E]] = layer match {
      case '{ $layer: ZLayer[in, e, out] } =>
        val inputs  = getRequirements[in]
        val outputs = getRequirements[out]
        Node(inputs, outputs, layer)
    }

    def getRequirements[T: Type]: List[TypeRepr] = {
      def loop(tpe: TypeRepr): List[TypeRepr] =
        tpe.dealias.simplified match {
          case AndType(lhs, rhs)                          => loop(lhs) ++ loop(rhs)
          case AppliedType(_, TypeBounds(_, _) :: _)      => Nil
          case other if other =:= TypeRepr.of[Any]        => Nil
          case other if other.dealias.simplified != other => loop(other)
          case other                                      => List(other.dealias)
        }

      loop(TypeRepr.of[T])
    }

    val layerToDebug: PartialFunction[LayerExpr[E], ZLayer.Debug] = {
      case '{ ZLayer.Debug.tree }    => ZLayer.Debug.Tree
      case '{ ZLayer.Debug.mermaid } => ZLayer.Debug.Mermaid
    }

    '{
      val trace = summonInline[Trace]

      ${
        val anyRepr      = TypeRepr.of[Any]
        val zlayerSymbol = TypeRepr.of[ZLayer[Any, Any, Any]].typeSymbol

        def typeToNode(tpe: TypeRepr): Node[TypeRepr, LayerExpr[E]] =
          Node(Nil, List(tpe), tpe.asType match { case '[t] => '{ ZLayer.environment[t](trace) } })

        // The vals bound to the layers written by the user. Only their output is
        // pruned to its static type, with `++`. That needs a `Tag`, which may not
        // exist for a composed sub-graph, so vals of shared sub-graphs are not here.
        val userLayers = collection.mutable.Set.empty[Symbol]

        // Whether the layer can be used as a layer with this input and output
        def conforms(tpe: TypeRepr, io: (TypeRepr, TypeRepr)): Boolean =
          (io._1.asType, io._2.asType) match {
            case ('[in], '[out]) => tpe <:< TypeRepr.of[ZLayer[in, E, out]]
          }

        // The input and output of a layer. Most types are written as `ZLayer[in, e, out]`, or are a union of
        // such types (`if (x) a else b`). For the others we ask the compiler, but only trust an answer that
        // `conforms`: a quoted pattern can widen the input `A | B` to `Any`, and lose the requirement.
        def layerIO(layer: LayerExpr[E]): (TypeRepr, TypeRepr) = {
          val tpe                   = layer.asTerm.tpe.widen.dealias
          def isBounds(t: TypeRepr) = t match { case TypeBounds(_, _) => true; case _ => false }
          def byShape(t: TypeRepr): Option[(TypeRepr, TypeRepr)] = t.widen.dealias match {
            case AppliedType(c, List(in, _, out)) if c.typeSymbol == zlayerSymbol && !isBounds(in) && !isBounds(out) =>
              Some((in, out))
            case OrType(l, r) =>
              for { (li, lo) <- byShape(l); (ri, ro) <- byShape(r) } yield (and(li, ri), OrType(lo, ro))
            case _ => None
          }
          def byPattern = layer match {
            case '{ $l: ZLayer[i, e, o] } => Some((TypeRepr.of[i], TypeRepr.of[o]))
            case _                        => None
          }
          def byBaseType = byShape(tpe.baseType(zlayerSymbol))

          byShape(tpe)
            .orElse(byPattern.filter(conforms(tpe, _)))
            .orElse(byBaseType.filter(conforms(tpe, _)))
            .getOrElse(
              report.errorAndAbort(s"Cannot determine the input and output types of a layer of type ${tpe.show}")
            )
        }

        // The types that an intersection is made of
        def parts(tpe: TypeRepr): List[TypeRepr] = tpe.dealias match {
          case AndType(l, r) => parts(l) ++ parts(r)
          case _             => List(tpe)
        }

        def checkProvided(required: TypeRepr, provided: TypeRepr): Unit = {
          val missing = parts(required).filterNot(provided <:< _)
          if (missing.nonEmpty)
            report.errorAndAbort(
              s"""Cannot provide the following types automatically: ${missing.map(_.show).distinct.mkString(", ")}
                 |
                 |Types with a wildcard, like Foo[?], and union types, like A | B, are not matched with the
                 |layers that could provide them. Compose these layers manually, with `>>>` and `++`.""".stripMargin
            )
        }

        // Leaves out the parts of `r` that `l` already has. Two layers can depend on the same shared sub-graph,
        // so without this, the type would grow with the number of paths through the dependency graph.
        def and(l: TypeRepr, r: TypeRepr): TypeRepr =
          if (l =:= anyRepr) r else parts(r).filterNot(l <:< _).foldLeft(l)(AndType(_, _))

        // The input and output of the composed layer, following the types of `++` and `>>>`. The generated code
        // is untyped, so this is what makes it safe. We can't rely on `LayerBuilder` for that: it doesn't see
        // all the requirements, because `getRequirements` drops `Foo[?]`, for example.
        def typeOfTree(tree: LayerTree[LayerExpr[E]]): (TypeRepr, TypeRepr) =
          tree.fold[(TypeRepr, TypeRepr)](
            (anyRepr, TypeRepr.of[Unit]),
            layerIO(_),
            { case ((li, lo), (ri, ro)) => (and(li, ri), and(lo, ro)) },
            { case ((li, lo), (ri, ro)) =>
              checkProvided(required = ri, provided = lo)
              (li, ro)
            }
          )

        var treeType: (TypeRepr, TypeRepr) = (anyRepr, TypeRepr.of[Unit])

        def composeH(lhs: LayerExpr[E], rhs: LayerExpr[E]): LayerExpr[E] = {
          val rhsTerm = rhs.asTerm
          rhsTerm match {
            case ident: Ident if userLayers(ident.symbol) =>
              layerIO(rhs)._2.asType match {
                case '[o] =>
                  '{ zipPruned[E, o]($lhs, $rhs)(summonInline) }
              }
            case _ =>
              '{ zipAll[E]($lhs, $rhs) }
          }
        }

        def composeV(lhs: LayerExpr[E], rhs: LayerExpr[E]): LayerExpr[E] =
          '{ feed[E]($lhs, $rhs)(using trace) }

        def buildFinalTree(tree: LayerTree[LayerExpr[E]]): LayerExpr[E] = {
          treeType = typeOfTree(tree)
          val layerExprs = tree.toList
          ValDef
            .let(Symbol.spliceOwner, layerExprs.map(_.asTerm)) { idents =>
              val exprMap = layerExprs.zip(idents.map(_.asExprOf[ZLayer[_, E, _]])).toMap

              userLayers ++= idents.map(_.symbol)

              // Each shared sub-graph is bound to one val, so it is a single ZLayer
              // *instance*. ZLayer's MemoMap is keyed on identity, so it sees one
              // entry per sub-graph instead of one per path through the dependency
              // graph (see issue #11053).
              val sharedRefs = collection.mutable.Map.empty[Int, Expr[ZLayer[_, E, _]]]

              def fold(t: LayerTree[LayerExpr[E]]): LayerExpr[E] =
                t.foldRefs[LayerExpr[E]]('{ ZLayer.unit }, exprMap, composeH, composeV, sharedRefs)

              // Each definition refers only to earlier ones, so nesting the
              // `ValDef.let`s in order binds every name before its first use.
              def bindAll(defs: List[(Int, LayerTree[LayerExpr[E]])]): Term =
                defs match {
                  case Nil => fold(tree).asTerm
                  case (id, body) :: rest =>
                    ValDef.let(Symbol.spliceOwner, fold(body).asTerm) { ident =>
                      sharedRefs(id) = ident.asExprOf[ZLayer[_, E, _]]
                      bindAll(rest)
                    }
                }

              bindAll(tree.sharedDefs)
            }
            .asExprOf[ZLayer[_, E, _]]
        }

        val remainder = if (inferRemainder) {
          RemainderMethod.Inferred
        } else {
          RemainderMethod.Provided(getRequirements[R0])
        }

        val builder = LayerBuilder[TypeRepr, LayerExpr[E]](
          target0 = getRequirements[R],
          remainder = remainder,
          providedLayers0 = layers.toList,
          layerToDebug = layerToDebug,
          typeEquals = _ <:< _,
          sideEffectType = TypeRepr.of[Unit],
          anyType = TypeRepr.of[Any],
          foldTree = buildFinalTree,
          method = provideMethod,
          exprToNode = getNode,
          typeToNode = typeToNode,
          showExpr = renderExpr,
          showType = _.show,
          reportWarn = report.warning,
          reportError = report.errorAndAbort
        )

        val builtExpr = builder.build

        val (inputRepr, outputRepr) = treeType

        // The callers check this too, with `asExprOf`, but its error message is hard to understand
        if (!inferRemainder) checkProvided(required = inputRepr, provided = TypeRepr.of[R0])
        // With `provideSomeShared`, the remainder provides the rest of `R`
        if (!provideMethod.isProvideSomeShared) checkProvided(required = TypeRepr.of[R], provided = outputRepr)

        // This is the type the layer really has, so the `asExprOf` of the callers is a genuine check
        inputRepr.asType match {
          case '[in] =>
            outputRepr.asType match {
              case '[out] =>
                '{ $builtExpr.asInstanceOf[ZLayer[in, E, out]] }
            }
        }
      }
    }
  }
}
