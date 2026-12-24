# Sample document

[Jump to the math](#math-and-money) or open [another file](docs/other.md).

## Text

Some **bold**, *italic*, ~~deleted~~ and `inline code`, a link to <https://example.org>, www.example.org and
mail@example.org. A note[^1], and another one[^named].

> A quote with a
> second line.

#hashtag is not a heading.

![A relative image](images/photo.png)

## Lists

- [x] Done
- [ ] Not done
  1. Nested
  2. List

## Table

| Formula | Details | Right |
|:--------|:-------:|------:|
| $x^2 + y^2 = 1$<br>$z = 0$ | Unit circle | 1 |
| Line 1<br/>Line 2<BR>Line 3 | `code` | 22 |

## Code

```kotlin
/** Says hello. */
fun main() {
    val count = 42
    println("Hello $count")
}
```

```unknown
<b>plain</b>
```

## Math and money

The book costs $50 and shipping is $10. Only "$50 and $10" stays text.

Inline: $E = mc^2$ and \(a^2 + b^2 = c^2\), and $`x < y`$.

$$\int_0^\infty e^{-x} dx = 1$$

\[\sum_{i=1}^n i = \frac{n(n+1)}{2}\]

```math
\begin{pmatrix} a & b \\ c & d \end{pmatrix}
```

Malformed: $\frac{incomplete$

---

HTML such as <b>this</b> loses its tags.

[^1]: The first note.
[^named]: The second note, with a [link](https://example.org).
