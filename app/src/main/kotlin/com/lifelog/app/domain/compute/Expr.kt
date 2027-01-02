package com.lifelog.app.domain.compute

/** A parsed formula. Built by [ExprParser]; the grammar is in docs/specs/next-release (CF). */
sealed interface Expr {
    data class Num(val value: Double) : Expr

    /** `{12}`, the stored form. A negative id is a field the editor has not saved yet. */
    data class FieldRef(val fieldId: Long) : Expr

    /** `[PORT1]` or a bare `PORT1`, the editing form. Never evaluated. */
    data class NameRef(val name: String) : Expr

    data class Neg(val operand: Expr) : Expr
    data class Binary(val op: BinaryOp, val left: Expr, val right: Expr) : Expr

    /** [function] is the lowercase name of a [FunctionRegistry] entry. */
    data class Call(val function: String, val args: List<Expr>) : Expr
}

enum class BinaryOp { ADD, SUB, MUL, DIV, POW }

enum class TokenKind {
    NUMBER,
    FIELD_ID,
    FIELD_NAME,

    /** A function name: an identifier followed by `(`. Any other identifier is a [FIELD_NAME]. */
    IDENT,
    PLUS,
    MINUS,
    STAR,
    SLASH,
    CARET,
    LEFT_PAREN,
    RIGHT_PAREN,
    COMMA
}

/** [text] is the source between [start] and [endExclusive], exactly as written. */
data class Token(
    val kind: TokenKind,
    val text: String,
    val start: Int,
    val endExclusive: Int
) {
    /** The name a [TokenKind.FIELD_NAME] refers to, without its brackets. */
    val fieldName: String get() = text.removeSurrounding("[", "]").trim()

    /** The id a [TokenKind.FIELD_ID] refers to. */
    val fieldId: Long get() = text.removeSurrounding("{", "}").toLong()
}
