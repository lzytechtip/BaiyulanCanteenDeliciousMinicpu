package soc

import scala.collection.mutable

// The rules of the shell's tetris (sw/games/tetris.c) and the screen it should show, written again from the
// description in README.md. A kind of piece is named by its colour. The falling piece is told where it goes; the
// kinds that come in are random, so they must be read off the screen.
class TetrisModel {
  import TetrisModel._

  var grid = Vector.fill(rows, cols)(0) // colours, 0: free
  var score, best, lines = 0
  var message = "Enter: start   Esc: leave"
  // The falling piece and the next one; None before the first game.
  var piece, next = Option.empty[Int]
  var (turns, x, y) = (0, 3, 0)

  def level: Int = math.min(lines / 10 + 1, 12)

  def newGame(): Unit = {
    grid = Vector.fill(rows, cols)(0)
    score = 0
    lines = 0
    message = ""
    enter()
  }
  private def enter(): Unit = { turns = 0; x = 3; y = 0 }

  private def squares(turns: Int, x: Int, y: Int) = cells(piece.get, turns).map { case (cx, cy) => (x + cx, y + cy) }
  def fits(turns: Int, x: Int, y: Int): Boolean =
    squares(turns, x, y).forall { case (cx, cy) => cx >= 0 && cx < cols && cy < rows && (cy < 0 || grid(cy)(cx) == 0) }
  private def floor: Int = Iterator.from(y).takeWhile(fits(turns, x, _)).toSeq.last
  def scored(points: Int): Unit = { score += points; best = math.max(best, score) }

  // The piece lands where it is; the next one has come in.
  def land(): Unit = {
    for ((cx, cy) <- squares(turns, x, y)) grid = grid.updated(cy, grid(cy).updated(cx, piece.get))
    val stay = grid.filter(_.contains(0))
    val full = rows - stay.size
    grid = Vector.fill(full, cols)(0) ++ stay
    scored(Seq(0, 100, 300, 500, 800)(full) * level)
    lines += full
    piece = next
    next = None
    enter()
  }
  // Space.
  def drop(): Unit = {
    scored(2 * (floor - y))
    y = floor
    land()
  }

  // The turns and columns to the right after which dropping leaves the lowest and smoothest pile.
  def bestMove: (Int, Int) = {
    val moves = for {
      t <- 0 until 4
      columns <- Seq(0 to 9, 0 to -9 by -1)
      dx <- columns.takeWhile(dx => fits(t, x + dx, y))
    } yield (t, dx)
    moves.distinct.minBy { case (t, dx) =>
      val after = new TetrisModel
      after.grid = grid
      after.piece = piece
      after.turns = t
      after.x = x + dx
      after.drop()
      val heights = (0 until cols).map(c => rows - (0 until rows).find(after.grid(_)(c) != 0).getOrElse(rows))
      val holes = heights.sum - after.grid.flatten.count(_ != 0)
      5 * heights.sum + 10 * holes + 2 * heights.sliding(2).map(h => math.abs(h(0) - h(1))).sum
    }
  }

  // Every pixel of the screen.
  def picture: Array[Int] = {
    val screen = new VgaTextModel
    def put(line: Int, column: Int, char: Int, color: Int, back: Int = 0): Unit = {
      val at = line * 128 + column
      screen.write(at / 2, (char | color << 8 | back << 12).toLong << (at % 2 * 16), 3 << (at % 2 * 2))
    }
    def text(line: Int, column: Int, color: Int, s: String): Unit =
      for ((c, i) <- s.zipWithIndex) put(line, column + i, c, color)
    def square(line: Int, column: Int, color: Int): Unit = {
      put(line, column, '[', 0, color)
      put(line, column + 1, ']', 0, color)
    }
    for (row <- 0 until 32; column <- 0 until 128) put(row, column, ' ', 7)

    text(1, 37, 14, "TETRIS")
    for ((s, i) <- keys.zipWithIndex) text(top + 2 * i, 5, 7, s)
    val numbers = Seq("Score" -> score, "Best" -> best, "Lines" -> lines, "Level" -> level)
    for (((name, n), i) <- numbers.zipWithIndex) text(top + 2 * i, right, 15, f"$name%-7s$n")
    text(nextLine, right, 15, "Next")
    for (kind <- next; (cx, cy) <- cells(kind, 0)) square(nextLine + 2 + cy, right + 2 * cx, kind)
    for (row <- 0 to rows; column <- left - 2 until left + 2 * cols + 2) put(top + row, column, ' ', 15, 8)
    for (row <- 0 until rows; column <- 0 until cols)
      if (grid(row)(column) != 0) square(top + row, left + 2 * column, grid(row)(column))
      else { put(top + row, left + 2 * column, ' ', 8); put(top + row, left + 2 * column + 1, 0xfa, 8) }
    for (kind <- piece) {
      for ((cx, cy) <- squares(turns, x, floor); half <- 0 to 1) put(top + cy, left + 2 * cx + half, 0xb0, kind)
      for ((cx, cy) <- squares(turns, x, y)) square(top + cy, left + 2 * cx, kind)
    }
    text(26, (80 - message.length) / 2, 15, message)
    screen.picture(0)
  }
}

object TetrisModel {
  val (rows, cols) = (20, 10)
  // The screen: the field's top left character, and where the score and the next piece are.
  val (top, left, right, nextLine) = (4, 30, 57, 13)
  val keys = Seq(
    "Left, Right  move",
    "Up           turn",
    "Down         faster",
    "Space        drop",
    "P            pause",
    "Esc          leave"
  )

  // The squares of each kind as it comes in, and the size of the box in which it turns (0: it does not).
  private val shapes: Map[Int, (Int, Seq[(Int, Int)])] = Map(
    11 -> (4, Seq((0, 1), (1, 1), (2, 1), (3, 1))), // I
    9 -> (3, Seq((0, 0), (0, 1), (1, 1), (2, 1))), // J
    6 -> (3, Seq((2, 0), (0, 1), (1, 1), (2, 1))), // L
    14 -> (0, Seq((1, 0), (2, 0), (1, 1), (2, 1))), // O
    10 -> (3, Seq((1, 0), (2, 0), (0, 1), (1, 1))), // S
    13 -> (3, Seq((1, 0), (0, 1), (1, 1), (2, 1))), // T
    12 -> (3, Seq((0, 0), (1, 0), (1, 1), (2, 1))) // Z
  )
  val kinds: Set[Int] = shapes.keySet
  // A turn to the right.
  def cells(kind: Int, turns: Int): Seq[(Int, Int)] = {
    val (size, start) = shapes(kind)
    if (size == 0) start else (0 until turns).foldLeft(start)((s, _) => s.map { case (x, y) => (size - 1 - y, x) })
  }

  // The colour of the character cell at this place on the screen, by its first pixel.
  private def color(picture: Array[Int], line: Int, column: Int): Int =
    (0 until 16).indexWhere(VgaTextModel.color(_) == picture(line * 16 * 640 + column * 8))
  // The piece that has just come in and the next one. All kinds have a square at (1, 1) of their box.
  def pieceIn(picture: Array[Int]): Int = color(picture, top + 1, left + 2 * 4)
  def nextIn(picture: Array[Int]): Int = color(picture, nextLine + 3, right + 2)
  // The first of the field's rows in which this column shows a colour.
  def firstRow(picture: Array[Int], column: Int): Int =
    (0 until rows).indexWhere(row => color(picture, top + row, left + 2 * column) > 0)
}
