package com.example.ai

import com.google.firebase.ai.type.FunctionCallPart
import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.Tool
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

object JoyrideAiSpec {
    const val LIVE_MODEL_NAME = "gemini-3.1-flash-live-preview"

    const val SYSTEM_INSTRUCTION =
        "You are Joyride, a voice assistant that operates the user's Android phone. " +
            "You get a screenshot about once per second. Use the tools to act; " +
            "coordinates are 0-1000 on the latest screenshot. Do one action, then check " +
            "the next screenshot before the next. Keep spoken replies short. Before " +
            "buying anything, sending a message, posting, deleting data or changing " +
            "settings, say what you're about to do and wait for the user to say yes. " +
            "Never enter passwords or payment details. Call end_session when the user is done."

    fun buildTools(): List<Tool> {
        val declarations = listOf(
            FunctionDeclaration(
                name = "tap",
                description = "Tap a point on the screen using 0-1000 coordinates relative to the latest screenshot.",
                parameters = mapOf(
                    "x" to Schema.integer("Horizontal coordinate from 0 (left) to 1000 (right)"),
                    "y" to Schema.integer("Vertical coordinate from 0 (top) to 1000 (bottom)"),
                ),
            ),
            FunctionDeclaration(
                name = "long_press",
                description = "Long-press a point on the screen for 600 ms using 0-1000 coordinates.",
                parameters = mapOf(
                    "x" to Schema.integer("Horizontal coordinate from 0 to 1000"),
                    "y" to Schema.integer("Vertical coordinate from 0 to 1000"),
                ),
            ),
            FunctionDeclaration(
                name = "swipe",
                description = "Swipe from (x1, y1) to (x2, y2) over 300 ms using 0-1000 coordinates.",
                parameters = mapOf(
                    "x1" to Schema.integer("Start X coordinate from 0 to 1000"),
                    "y1" to Schema.integer("Start Y coordinate from 0 to 1000"),
                    "x2" to Schema.integer("End X coordinate from 0 to 1000"),
                    "y2" to Schema.integer("End Y coordinate from 0 to 1000"),
                ),
            ),
            FunctionDeclaration(
                name = "scroll",
                description = "Scroll the screen in a direction. 'down' swipes upward to reveal content below.",
                parameters = mapOf(
                    "direction" to Schema.enumeration(
                        values = listOf("up", "down", "left", "right"),
                        description = "Scroll direction: up, down, left, or right"
                    ),
                ),
            ),
            FunctionDeclaration(
                name = "type_text",
                description = "Append text into the currently focused editable field. Never use for passwords.",
                parameters = mapOf(
                    "text" to Schema.string("Text to append to the focused input field"),
                ),
            ),
            FunctionDeclaration(
                name = "press_key",
                description = "Trigger a navigation or keyboard key action: back, home, recents, or enter.",
                parameters = mapOf(
                    "key" to Schema.enumeration(
                        values = listOf("back", "home", "recents", "enter"),
                        description = "Key action to perform"
                    ),
                ),
            ),
            FunctionDeclaration(
                name = "show_label",
                description = "Display a small floating caption overlay on screen for 5 seconds.",
                parameters = mapOf(
                    "text" to Schema.string("Short status or caption message to display"),
                ),
            ),
            FunctionDeclaration(
                name = "end_session",
                description = "End the Joyride voice session and stop screen and microphone sharing.",
                parameters = emptyMap(),
            ),
        )
        return listOf(Tool.functionDeclarations(declarations))
    }
}

sealed interface JoyrideToolCall {
    val rawName: String

    data class Tap(val x: Float, val y: Float) : JoyrideToolCall {
        override val rawName: String = "tap"
    }

    data class LongPress(val x: Float, val y: Float) : JoyrideToolCall {
        override val rawName: String = "long_press"
    }

    data class Swipe(val x1: Float, val y1: Float, val x2: Float, val y2: Float) : JoyrideToolCall {
        override val rawName: String = "swipe"
    }

    data class Scroll(val direction: ScrollDirection) : JoyrideToolCall {
        override val rawName: String = "scroll"
    }

    data class TypeText(val text: String) : JoyrideToolCall {
        override val rawName: String = "type_text"
    }

    data class PressKey(val key: KeyAction) : JoyrideToolCall {
        override val rawName: String = "press_key"
    }

    data class ShowLabel(val text: String) : JoyrideToolCall {
        override val rawName: String = "show_label"
    }

    data object EndSession : JoyrideToolCall {
        override val rawName: String = "end_session"
    }

    data class Unknown(override val rawName: String) : JoyrideToolCall
}

enum class ScrollDirection { UP, DOWN, LEFT, RIGHT }

enum class KeyAction { BACK, HOME, RECENTS, ENTER }

fun FunctionCallPart.toJoyrideToolCall(): JoyrideToolCall = joyrideToolCallOf(name, args)

/** Shared parser, also used by the direct (API key) Gemini Live connection. */
fun joyrideToolCallOf(name: String, args: Map<String, JsonElement>): JoyrideToolCall {
    fun numberArg(key: String): Float? {
        val primitive = args[key] as? JsonPrimitive ?: return null
        return primitive.doubleOrNull?.toFloat() ?: primitive.intOrNull?.toFloat()
    }

    fun stringArg(key: String): String? {
        val primitive = args[key] as? JsonPrimitive ?: return null
        return primitive.content
    }

    return when (name) {
        "tap" -> {
            val x = numberArg("x") ?: return JoyrideToolCall.Unknown(name)
            val y = numberArg("y") ?: return JoyrideToolCall.Unknown(name)
            JoyrideToolCall.Tap(x.coerceIn(0f, 1000f), y.coerceIn(0f, 1000f))
        }
        "long_press" -> {
            val x = numberArg("x") ?: return JoyrideToolCall.Unknown(name)
            val y = numberArg("y") ?: return JoyrideToolCall.Unknown(name)
            JoyrideToolCall.LongPress(x.coerceIn(0f, 1000f), y.coerceIn(0f, 1000f))
        }
        "swipe" -> {
            val x1 = numberArg("x1") ?: return JoyrideToolCall.Unknown(name)
            val y1 = numberArg("y1") ?: return JoyrideToolCall.Unknown(name)
            val x2 = numberArg("x2") ?: return JoyrideToolCall.Unknown(name)
            val y2 = numberArg("y2") ?: return JoyrideToolCall.Unknown(name)
            JoyrideToolCall.Swipe(
                x1.coerceIn(0f, 1000f),
                y1.coerceIn(0f, 1000f),
                x2.coerceIn(0f, 1000f),
                y2.coerceIn(0f, 1000f),
            )
        }
        "scroll" -> {
            val dir = when (stringArg("direction")?.lowercase()) {
                "up" -> ScrollDirection.UP
                "down" -> ScrollDirection.DOWN
                "left" -> ScrollDirection.LEFT
                "right" -> ScrollDirection.RIGHT
                else -> return JoyrideToolCall.Unknown(name)
            }
            JoyrideToolCall.Scroll(dir)
        }
        "type_text" -> {
            val text = stringArg("text") ?: return JoyrideToolCall.Unknown(name)
            JoyrideToolCall.TypeText(text)
        }
        "press_key" -> {
            val key = when (stringArg("key")?.lowercase()) {
                "back" -> KeyAction.BACK
                "home" -> KeyAction.HOME
                "recents" -> KeyAction.RECENTS
                "enter" -> KeyAction.ENTER
                else -> return JoyrideToolCall.Unknown(name)
            }
            JoyrideToolCall.PressKey(key)
        }
        "show_label" -> {
            val text = stringArg("text") ?: return JoyrideToolCall.Unknown(name)
            JoyrideToolCall.ShowLabel(text)
        }
        "end_session" -> JoyrideToolCall.EndSession
        else -> JoyrideToolCall.Unknown(name)
    }
}
