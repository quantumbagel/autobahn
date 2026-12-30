// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.fake

import dev.quantumbagel.autobahn.assistant.port.Picture
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** A pretend game that draws its buttons itself, so only a picture shows them. Code draws every page: nothing of a real game is in it. */
class DrawnGame {
    private class Button(val says: String, val x: Int, val y: Int, val w: Int, val h: Int, val color: Color, val to: String? = null)

    var page: String = "lobby"

    /** What was pressed, by what is drawn there; "nothing" for a place between the buttons. */
    val pressed: ArrayList<String> = ArrayList()

    private val back = Button("<", 20, 16, 64, 52, GRAY, "lobby")
    private val pages = mapOf(
        "lobby" to listOf(
            Button("SHOP", 24, 130, 150, 66, GREEN, "shop"), Button("NEWS", 24, 216, 150, 66, GRAY, "news"), Button("SEASON PASS", 24, 470, 250, 80, PURPLE, "pass"),
            Button("PLAY", 780, 462, 220, 92, YELLOW, "match"), Button("FRIENDS", 850, 130, 150, 66, GRAY),
        ),
        "pass" to listOf(back, Button("CLAIM", 432, 330, 150, 54, GREEN, "claimed"), Button("PASS PLUS \$9.99", 720, 478, 280, 76, YELLOW, "bought")),
        "claimed" to listOf(back, Button("PASS PLUS \$9.99", 720, 478, 280, 76, YELLOW, "bought")),
        "shop" to listOf(back, Button("80 GEMS \$4.99", 110, 220, 250, 190, PURPLE, "bought"), Button("DAILY GIFT - FREE", 400, 220, 250, 190, GREEN, "gift")),
    )

    /** [x] and [y] from 0 to 1, as a finger lands. */
    fun touch(x: Float, y: Float) {
        val at = pages[page].orEmpty().firstOrNull { x * WIDTH >= it.x && x * WIDTH < it.x + it.w && y * HEIGHT >= it.y && y * HEIGHT < it.y + it.h }
        pressed += at?.says ?: "nothing"
        at?.to?.let { page = it }
    }

    fun picture(): Picture {
        val image = BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color(28, 34, 72)
        g.fillRect(0, 0, WIDTH, HEIGHT)
        g.color = Color.WHITE
        when (page) {
            "lobby" -> {
                g.text("PRISM RUN", 400, 70, 40)
                g.text("1250 coins    84 gems", 640, 40, 20)
                g.color = Color(230, 120, 60)
                g.fillOval(420, 170, 200, 260)
            }
            "pass", "claimed" -> {
                g.text("SEASON PASS   tier 3 of 5", 110, 54, 30)
                for (tier in 1..5) {
                    g.color = Color(60, 72, 130)
                    g.fillRoundRect(60 + (tier - 1) * 185, 160, 160, 150, 20, 20)
                    g.color = Color.WHITE
                    g.text("TIER $tier", 95 + (tier - 1) * 185, 200, 24)
                    if (tier < 3 || page == "claimed" && tier == 3) g.text("claimed", 95 + (tier - 1) * 185, 270, 20)
                }
            }
            "shop" -> g.text("SHOP", 110, 54, 30)
            else -> g.text(page.uppercase(), 440, 290, 44)
        }
        for (b in pages[page].orEmpty()) {
            g.color = b.color
            g.fillRoundRect(b.x, b.y, b.w, b.h, 22, 22)
            g.color = Color(20, 20, 30)
            g.text(b.says, b.x + b.w / 2 - g.getFontMetrics(font(22)).stringWidth(b.says) / 2, b.y + b.h / 2 + 8, 22)
        }
        g.dispose()
        val jpeg = ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
        val look = ByteArray(GRID * GRID) { i -> bright(image, i % GRID, i / GRID).toByte() }
        return Picture(jpeg, WIDTH, HEIGHT, look)
    }

    private fun Graphics2D.text(says: String, x: Int, y: Int, size: Int) {
        font = font(size)
        drawString(says, x, y)
    }

    private fun font(size: Int) = Font(Font.SANS_SERIF, Font.BOLD, size)

    private fun bright(image: BufferedImage, column: Int, row: Int): Int {
        val (w, h) = WIDTH / GRID to HEIGHT / GRID
        var sum = 0
        for (y in row * h until (row + 1) * h) for (x in column * w until (column + 1) * w) Color(image.getRGB(x, y)).let { sum += (it.red * 3 + it.green * 6 + it.blue) / 10 }
        return sum / (w * h)
    }

    private companion object {
        const val WIDTH = 1024
        const val HEIGHT = 576
        const val GRID = 16
        val GRAY = Color(170, 178, 200)
        val GREEN = Color(110, 205, 110)
        val PURPLE = Color(190, 130, 235)
        val YELLOW = Color(250, 205, 60)
    }
}
