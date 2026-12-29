package me.shirazu.dshmizar.ui.shell

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import me.shirazu.dshmizar.domain.AgentEngine
import me.shirazu.dshmizar.ui.LocalMizarDark

/**
 * One agent's own mark, in the colour that mark is known by.
 *
 * Ported from iOS `Views/AgentMark.swift` and its `AgentMark*` vector assets. DSH
 * is DeepSeek's whale, Claude is the sunburst, Codex is OpenAI's knot, OpenCode is
 * the tall squared O, Grok is the ring cut by a slash, and Antigravity is the
 * rising-apex chevron over its levitating base. A mark is per engine, not per
 * surface: Codex GUI and Codex CLI share the same knot, and the text label
 * beside the mark says which.
 *
 * Drawn as Compose vectors on a 24x24 viewport so one drawing serves every size.
 * The mark is decorative -- the row already carries the engine's name -- and is
 * hidden from accessibility services.
 */
@Composable
fun AgentMark(
    engine: AgentEngine,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val dark = LocalMizarDark.current
    val path = remember(engine) { markPath(engine) }
    Canvas(
        modifier = modifier
            .size(size)
            .clearAndSetSemantics { },
    ) {
        val unit = this.size.minDimension / AgentMarkGeometry.VIEWPORT
        if (unit <= 0f) return@Canvas
        withTransform({
            scale(unit, unit, pivot = Offset.Zero)
        }) {
            when (engine) {
                AgentEngine.DSH -> drawPath(path, color = DshMarkColor)
                AgentEngine.CLAUDE -> drawPath(path, color = ClaudeMarkColor)
                AgentEngine.OPENCODE ->
                    drawPath(path, color = if (dark) Color.White else OpenCodeLightInk)
                AgentEngine.GROK ->
                    drawPath(path, color = if (dark) Color.White else Color.Black)
                AgentEngine.CODEX -> drawPath(
                    path,
                    brush = Brush.linearGradient(
                        colors = listOf(CodexStart, CodexEnd),
                        start = Offset.Zero,
                        end = Offset(AgentMarkGeometry.VIEWPORT, AgentMarkGeometry.VIEWPORT),
                    ),
                )
                AgentEngine.ANTIGRAVITY -> drawPath(
                    path,
                    brush = Brush.linearGradient(
                        colors = listOf(AntigravityStart, AntigravityEnd),
                        start = Offset.Zero,
                        end = Offset(AgentMarkGeometry.VIEWPORT, AgentMarkGeometry.VIEWPORT),
                    ),
                )
            }
        }
    }
}

/** The vector outline of each engine's mark, on a 24x24 viewport. */
internal object AgentMarkGeometry {
    const val VIEWPORT = 24f

    /** Every engine that has a mark. */
    val engines: List<AgentEngine> = AgentEngine.entries

    fun pathData(engine: AgentEngine): String = when (engine) {
        AgentEngine.DSH -> DSH_PATH
        AgentEngine.CLAUDE -> CLAUDE_PATH
        AgentEngine.CODEX -> CODEX_PATH
        AgentEngine.OPENCODE -> OPENCODE_PATH
        AgentEngine.GROK -> GROK_PATH
        AgentEngine.ANTIGRAVITY -> ANTIGRAVITY_PATH
    }

    private const val DSH_PATH = """M23.748 4.482 c-.254 -.124 -.364 .113 -.512 .234 -.051 .039 -.094 .09 -.137 .136 -.372 .397 -.806 .657 -1.373 .626 -.829 -.046 -1.537 .214 -2.163 .848 -.133 -.782 -.575 -1.248 -1.247 -1.548 -.352 -.156 -.708 -.311 -.955 -.65 -.172 -.241 -.219 -.51 -.305 -.774 -.055 -.16 -.11 -.323 -.293 -.35 -.2 -.031 -.278 .136 -.356 .276 -.313 .572 -.434 1.202 -.422 1.84 .027 1.436 .633 2.58 1.838 3.393 .137 .093 .172 .187 .129 .323 -.082 .28 -.18 .552 -.266 .833 -.055 .179 -.137 .217 -.329 .14 a5.526 5.526 0 0 1 -1.736 -1.18 c-.857 -.828 -1.631 -1.742 -2.597 -2.458 a11.365 11.365 0 0 0 -.689 -.471 c-.985 -.957 .13 -1.743 .388 -1.836 .27 -.098 .093 -.432 -.779 -.428 -.872 .004 -1.67 .295 -2.687 .684 a3.055 3.055 0 0 1 -.465 .137 9.597 9.597 0 0 0 -2.883 -.102 c-1.885 .21 -3.39 1.102 -4.497 2.623 C.082 8.606 -.231 10.684 .152 12.85 c.403 2.284 1.569 4.175 3.36 5.653 1.858 1.533 3.997 2.284 6.438 2.14 1.482 -.085 3.133 -.284 4.994 -1.86 .47 .234 .962 .327 1.78 .397 .63 .059 1.236 -.03 1.705 -.128 .735 -.156 .684 -.837 .419 -.961 -2.155 -1.004 -1.682 -.595 -2.113 -.926 1.096 -1.296 2.746 -2.642 3.392 -7.003 .05 -.347 .007 -.565 0 -.845 -.004 -.17 .035 -.237 .23 -.256 a4.173 4.173 0 0 0 1.545 -.475 c1.396 -.763 1.96 -2.015 2.093 -3.517 .02 -.23 -.004 -.467 -.247 -.588 zM11.581 18 c-2.089 -1.642 -3.102 -2.183 -3.52 -2.16 -.392 .024 -.321 .471 -.235 .763 .09 .288 .207 .486 .371 .739 .114 .167 .192 .416 -.113 .603 -.673 .416 -1.842 -.14 -1.897 -.167 -1.361 -.802 -2.5 -1.86 -3.301 -3.307 -.774 -1.393 -1.224 -2.887 -1.298 -4.482 -.02 -.386 .093 -.522 .477 -.592 a4.696 4.696 0 0 1 1.529 -.039 c2.132 .312 3.946 1.265 5.468 2.774 .868 .86 1.525 1.887 2.202 2.891 .72 1.066 1.494 2.082 2.48 2.914 .348 .292 .625 .514 .891 .677 -.802 .09 -2.14 .11 -3.054 -.614 zm1 -6.44 a.306 .306 0 0 1 .415 -.287 .302 .302 0 0 1 .2 .288 .306 .306 0 0 1 -.31 .307 .303 .303 0 0 1 -.304 -.308 zm3.11 1.596 c-.2 .081 -.399 .151 -.59 .16 a1.245 1.245 0 0 1 -.798 -.254 c-.274 -.23 -.47 -.358 -.552 -.758 a1.73 1.73 0 0 1 .016 -.588 c.07 -.327 -.008 -.537 -.239 -.727 -.187 -.156 -.426 -.199 -.688 -.199 a.559 .559 0 0 1 -.254 -.078 c-.11 -.054 -.2 -.19 -.114 -.358 .028 -.054 .16 -.186 .192 -.21 .356 -.202 .767 -.136 1.146 .016 .352 .144 .618 .408 1.001 .782 .391 .451 .462 .576 .685 .914 .176 .265 .336 .537 .445 .848 .067 .195 -.019 .354 -.25 .452 z"""
    private const val CLAUDE_PATH = """M4.709 15.955 l4.72 -2.647 .08 -.23 -.08 -.128 H9.2 l-.79 -.048 -2.698 -.073 -2.339 -.097 -2.266 -.122 -.571 -.121 L0 11.784 l.055 -.352 .48 -.321 .686 .06 1.52 .103 2.278 .158 1.652 .097 2.449 .255 h.389 l.055 -.157 -.134 -.098 -.103 -.097 -2.358 -1.596 -2.552 -1.688 -1.336 -.972 -.724 -.491 -.364 -.462 -.158 -1.008 .656 -.722 .881 .06 .225 .061 .893 .686 1.908 1.476 2.491 1.833 .365 .304 .145 -.103 .019 -.073 -.164 -.274 -1.355 -2.446 -1.446 -2.49 -.644 -1.032 -.17 -.619 a2.97 2.97 0 0 1 -.104 -.729 L6.283 .134 6.696 0 l.996 .134 .42 .364 .62 1.414 1.002 2.229 1.555 3.03 .456 .898 .243 .832 .091 .255 h.158 V9.01 l.128 -1.706 .237 -2.095 .23 -2.695 .08 -.76 .376 -.91 .747 -.492 .584 .28 .48 .685 -.067 .444 -.286 1.851 -.559 2.903 -.364 1.942 h.212 l.243 -.242 .985 -1.306 1.652 -2.064 .73 -.82 .85 -.904 .547 -.431 h1.033 l.76 1.129 -.34 1.166 -1.064 1.347 -.881 1.142 -1.264 1.7 -.79 1.36 .073 .11 .188 -.02 2.856 -.606 1.543 -.28 1.841 -.315 .833 .388 .091 .395 -.328 .807 -1.969 .486 -2.309 .462 -3.439 .813 -.042 .03 .049 .061 1.549 .146 .662 .036 h1.622 l3.02 .225 .79 .522 .474 .638 -.079 .485 -1.215 .62 -1.64 -.389 -3.829 -.91 -1.312 -.329 h-.182 v.11 l1.093 1.068 2.006 1.81 2.509 2.33 .127 .578 -.322 .455 -.34 -.049 -2.205 -1.657 -.851 -.747 -1.926 -1.62 h-.128 v.17 l.444 .649 2.345 3.521 .122 1.08 -.17 .353 -.608 .213 -.668 -.122 -1.374 -1.925 -1.415 -2.167 -1.143 -1.943 -.14 .08 -.674 7.254 -.316 .37 -.729 .28 -.607 -.461 -.322 -.747 .322 -1.476 .389 -1.924 .315 -1.53 .286 -1.9 .17 -.632 -.012 -.042 -.14 .018 -1.434 1.967 -2.18 2.945 -1.726 1.845 -.414 .164 -.717 -.37 .067 -.662 .401 -.589 2.388 -3.036 1.44 -1.882 .93 -1.086 -.006 -.158 h-.055 L4.132 18.56 l-1.13 .146 -.487 -.456 .061 -.746 .231 -.243 1.908 -1.312 -.006 .006 z"""
    private const val CODEX_PATH = """M9.205 8.658 v-2.26 c0 -.19 .072 -.333 .238 -.428 l4.543 -2.616 c.619 -.357 1.356 -.523 2.117 -.523 2.854 0 4.662 2.212 4.662 4.566 0 .167 0 .357 -.024 .547 l-4.71 -2.759 a.797 .797 0 0 0 -.856 0 l-5.97 3.473 zm10.609 8.8 V12.06 c0 -.333 -.143 -.57 -.429 -.737 l-5.97 -3.473 1.95 -1.118 a.433 .433 0 0 1 .476 0 l4.543 2.617 c1.309 .76 2.189 2.378 2.189 3.948 0 1.808 -1.07 3.473 -2.76 4.163 zM7.802 12.703 l-1.95 -1.142 c-.167 -.095 -.239 -.238 -.239 -.428 V5.899 c0 -2.545 1.95 -4.472 4.591 -4.472 1 0 1.927 .333 2.712 .928 L8.23 5.067 c-.285 .166 -.428 .404 -.428 .737 v6.898 zM12 15.128 l-2.795 -1.57 v-3.33 L12 8.658 l2.795 1.57 v3.33 L12 15.128 zm1.796 7.23 c-1 0 -1.927 -.332 -2.712 -.927 l4.686 -2.712 c.285 -.166 .428 -.404 .428 -.737 v-6.898 l1.974 1.142 c.167 .095 .238 .238 .238 .428 v5.233 c0 2.545 -1.974 4.472 -4.614 4.472 zm-5.637 -5.303 l-4.544 -2.617 c-1.308 -.761 -2.188 -2.378 -2.188 -3.948 A4.482 4.482 0 0 1 4.21 6.327 v5.423 c0 .333 .143 .571 .428 .738 l5.947 3.449 -1.95 1.118 a.432 .432 0 0 1 -.476 0 zm-.262 3.9 c-2.688 0 -4.662 -2.021 -4.662 -4.519 0 -.19 .024 -.38 .047 -.57 l4.686 2.71 c.286 .167 .571 .167 .856 0 l5.97 -3.448 v2.26 c0 .19 -.07 .333 -.237 .428 l-4.543 2.616 c-.619 .357 -1.356 .523 -2.117 .523 zm5.899 2.83 a5.947 5.947 0 0 0 5.827 -4.756 C22.287 18.339 24 15.84 24 13.296 c0 -1.665 -.713 -3.282 -1.998 -4.448 .119 -.5 .19 -.999 .19 -1.498 0 -3.401 -2.759 -5.947 -5.946 -5.947 -.642 0 -1.26 .095 -1.88 .31 A5.962 5.962 0 0 0 10.205 0 a5.947 5.947 0 0 0 -5.827 4.757 C1.713 5.447 0 7.945 0 10.49 c0 1.666 .713 3.283 1.998 4.448 -.119 .5 -.19 1 -.19 1.499 0 3.401 2.759 5.946 5.946 5.946 .642 0 1.26 -.095 1.88 -.309 a5.96 5.96 0 0 0 4.162 1.713 z"""
    private const val OPENCODE_PATH = """M4 2H20V22H4ZM8 6V18H16V6Z"""
    private const val GROK_PATH = """m24 .389-3.3 3.33v-.01L9.27 15.295l7.978-5.943c.391-.292.95-.178 1.137.275.98 2.387.541 5.255-1.41 7.225s-4.667 2.401-7.149 1.418l-2.71 1.267c3.888 2.683 8.61 2.02 11.562-.96 2.34-2.363 3.064-5.583 2.386-8.487l.008.006c-.983-4.266.241-5.97 2.75-9.457zM11.922 3.115A8.93 8.93 0 0 0 5.984 5.76c-2.533 2.556-3.33 6.487-1.963 9.842 1.022 2.507-.652 4.28-2.34 6.07-.597.634-1.198 1.268-1.681 1.94l7.621-6.87.002-.002c-2.791-2.69-2.311-6.856.07-9.258C9.455 5.705 12.34 4.98 14.86 6.047l2.705-1.262a7.8 7.8 0 0 0-1.828-1.006 8.9 8.9 0 0 0-3.814-.664"""
    private const val ANTIGRAVITY_PATH = """M12 3.8 2.8 14.6h3.3L12 7.6l5.9 7h3.3L12 3.8Zm-4.2 13.4a1.2 1.2 0 1 0 0 2.4h8.4a1.2 1.2 0 1 0 0-2.4H7.8Z"""
}

private fun markPath(engine: AgentEngine): Path {
    val path = PathParser()
        .parsePathString(AgentMarkGeometry.pathData(engine))
        .toPath()
    // OpenCode's squared O is a hole cut out of the square by even-odd fill.
    if (engine == AgentEngine.OPENCODE) path.fillType = PathFillType.EvenOdd
    return path
}

private val DshMarkColor = Color(0xFF4D6BFE)
private val ClaudeMarkColor = Color(0xFFD97757)
private val OpenCodeLightInk = Color(0xFF211E1E)
private val CodexStart = Color(0xFF5C87FF)
private val CodexEnd = Color(0xFFA866FF)
private val AntigravityStart = Color(0xFF3890FF)
private val AntigravityEnd = Color(0xFF14C8E1)
