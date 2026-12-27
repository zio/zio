package zio.internal.macros

import zio._
import zio.internal.TerminalRendering

import scala.reflect.macros.blackbox

private[zio] trait LayerMacroUtils {
  val c: blackbox.Context
  import c.universe._

  type LayerExpr = Expr[ZLayer[_, _, _]]

  private def verifyLayers(layers: Seq[LayerExpr]): Unit =
    for (layer <- layers) {
      layer.tree match {
        case Apply(tree, _) =>
          tree.tpe match {
            case MethodType(params, _) =>
              val methodName          = tree.toString()
              val fullMethodSignature = s"def $methodName${tree.tpe}"

              val byNameParameters =
                params.filter(s => isByName(s.typeSignature)).map(s => s"${s.name}: ${s.typeSignature}")

              if (byNameParameters.nonEmpty) {
                c.abort(
                  NoPosition,
                  TerminalRendering.byNameParameterInMacroError(methodName, fullMethodSignature, byNameParameters)
                )
              }
          }
        case _ => ()
      }
    }

  private def isByName(tpe: Type): Boolean =
    tpe.typeSymbol.isClass && tpe.typeSymbol.asClass == definitions.ByNameParamClass

  def constructLayer[R0: WeakTypeTag, R: WeakTypeTag, E](
    layers: Seq[LayerExpr],
    provideMethod: ProvideMethod
  ): Expr[ZLayer[R0, E, R]] = {
    verifyLayers(layers)
    val debug = typeOf[ZLayer.Debug.type].termSymbol
    val debugMap: PartialFunction[LayerExpr, ZLayer.Debug] = {
      case Expr(q"$prefix.tree") if prefix.symbol == debug    => ZLayer.Debug.Tree
      case Expr(q"$prefix.mermaid") if prefix.symbol == debug => ZLayer.Debug.Mermaid
    }

    val trace           = c.freshName(TermName("trace"))
    val compose         = c.freshName(TermName("compose"))
    var usesEnvironment = false
    var usesCompose     = false

    def typeToNode(tpe: Type): Node[Type, LayerExpr] = {
      usesEnvironment = true
      Node(Nil, List(tpe), c.Expr(q"${reify(ZLayer)}.environment[$tpe]($trace)"))
    }

    def buildFinalTree(tree: LayerTree[LayerExpr]): LayerExpr = {
      val memoList: List[(LayerExpr, LayerExpr)] =
        tree.toList.map(_ -> c.Expr[ZLayer[_, _, _]](q"${c.freshName(TermName("layer"))}"))
      val definitions = memoList.map { case (expr, memoizedNode) =>
        q"val ${TermName(memoizedNode.tree.toString)} = $expr"
      }

      // Only the output of a layer written by the user is pruned to its static
      // type, with `++`. That needs a `Tag`, which may not exist for a composed
      // sub-graph, so the names of shared sub-graphs must not match here.
      val userLayers = memoList.map { case (_, name) => name.tree.toString }.toSet

      // Each shared sub-graph is bound to one `val`, so it is a single ZLayer
      // *instance*. ZLayer's MemoMap is keyed on identity, so it sees one entry
      // per sub-graph instead of one per path through the dependency graph.
      val sharedNames = tree.sharedDefs.map { case (id, _) => id -> c.freshName(TermName("shared")) }.toMap

      def layerExprOf(tree: LayerTree[LayerExpr]): LayerExpr = tree.foldRefs[LayerExpr](
        z = reify(ZLayer.unit),
        value = memoList.toMap,
        composeH = {
          case (lhs, Expr(rhs: Ident)) if userLayers(rhs.toString) => c.Expr(q"$lhs ++ $rhs")
          case (lhs, rhs)                                          => c.Expr(q"$lhs +!+ $rhs")
        },
        composeV = (lhs, rhs) => {
          usesCompose = true
          c.Expr(q"$compose($lhs, $rhs)")
        },
        ref = id => c.Expr(q"${sharedNames(id)}")
      )

      // In dependency order, so each name is defined before its first use.
      val sharedDefinitions = tree.sharedDefs.map { case (id, body) =>
        q"val ${sharedNames(id)} = ${layerExprOf(body)}"
      }
      val layerExpr = layerExprOf(tree)

      val traceVal = if (usesEnvironment || usesCompose) {
        List(q"val $trace = ${reify(Predef)}.implicitly[${typeOf[Trace]}]")
      } else {
        Nil
      }

      val composeDef = if (usesCompose) {
        val ZLayer = typeOf[ZLayer[_, _, _]].typeSymbol
        val R0     = weakTypeOf[R0]
        val E      = c.freshName(TypeName("E"))
        val O1     = c.freshName(TypeName("O1"))
        val O2     = c.freshName(TypeName("O2"))
        // The input type is fixed to `R0`. If it were inferred, the type of each
        // shared definition would be an intersection that grows with the number of
        // paths through the graph.
        List(q"""
          def $compose[$E, $O1, $O2](
            lhs: $ZLayer[$R0, $E, $O1],
            rhs: $ZLayer[$O1, $E, $O2]
          ): $ZLayer[$R0, $E, $O2] = lhs.>>>(rhs)($trace)
        """)
      } else {
        Nil
      }

      c.Expr(q"""
        ..$traceVal
        ..$composeDef
        ..$definitions
        ..$sharedDefinitions
        $layerExpr
      """)
    }

    val builder = LayerBuilder[Type, LayerExpr](
      target0 = getRequirements[R],
      remainder = RemainderMethod.Provided(getRequirements[R0]),
      providedLayers0 = layers.toList,
      layerToDebug = debugMap,
      sideEffectType = definitions.UnitTpe,
      anyType = definitions.AnyTpe,
      typeEquals = _ <:< _,
      foldTree = buildFinalTree,
      method = provideMethod,
      exprToNode = getNode,
      typeToNode = typeToNode,
      showExpr = expr => CleanCodePrinter.show(c)(expr.tree),
      showType = _.toString,
      reportWarn = c.warning(c.enclosingPosition, _),
      reportError = c.abort(c.enclosingPosition, _)
    )

    c.Expr[ZLayer[R0, E, R]](builder.build.tree)
  }

  def provideBaseImpl[F[_, _, _], R0: WeakTypeTag, R: WeakTypeTag, E, A](
    layers: Seq[LayerExpr],
    method: String,
    provideMethod: ProvideMethod
  ): Expr[F[R0, E, A]] = {
    val expr = constructLayer[R0, R, E](layers, provideMethod)
    c.Expr[F[R0, E, A]](q"${c.prefix}.${TermName(method)}($expr)")
  }

  /**
   * Converts a LayerExpr to a Node annotated by the Layer's input and output
   * types.
   */
  def getNode(layer: LayerExpr): Node[Type, LayerExpr] = {
    val typeArgs = layer.actualType.dealias.typeArgs
    // ZIO[in, _, out]
    val in  = typeArgs.head
    val out = typeArgs(2)
    Node(getRequirements(in), getRequirements(out), layer)
  }

  def getRequirements[T: WeakTypeTag]: List[Type] =
    getRequirements(weakTypeOf[T])

  def getRequirements(tpe: Type): List[Type] = {
    val intersectionTypes = tpe.dealias.map(_.dealias).intersectionTypes

    intersectionTypes
      .map(_.dealias)
      .filterNot(_.isAny)
      .distinct
  }

  def assertProperVarArgs(layer: Seq[Expr[_]]): Unit = {
    val _ = layer.map(_.tree) collect { case Typed(_, Ident(typeNames.WILDCARD_STAR)) =>
      c.abort(
        c.enclosingPosition,
        "Auto-construction cannot work with `someList: _*` syntax.\nPlease pass the layers themselves into this method."
      )
    }
  }

  implicit class TypeOps(self: Type) {
    def isAny: Boolean = self.dealias.typeSymbol == typeOf[Any].typeSymbol

    /**
     * Given a type `A with B with C` You'll get back List[A,B,C]
     */
    def intersectionTypes: List[Type] =
      self.dealias match {
        case t: RefinedType =>
          t.parents.flatMap(_.intersectionTypes)
        case TypeRef(_, sym, _) if sym.info.isInstanceOf[RefinedTypeApi] =>
          sym.info.intersectionTypes
        case other =>
          List(other)
      }
  }

}
