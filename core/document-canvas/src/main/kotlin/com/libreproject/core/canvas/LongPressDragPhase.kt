package com.libreproject.core.canvas

/**
 * Phases of a long-press gesture on the document canvas. A long press always starts a selection
 * ([START]); moving the finger without lifting extends it ([MOVE]) until the finger lifts ([END]) or
 * the gesture is taken away, e.g. by a second finger or the composable leaving ([CANCEL]).
 */
enum class LongPressDragPhase { START, MOVE, END, CANCEL }
