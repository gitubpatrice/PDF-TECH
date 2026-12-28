// attendu : NestedBlockDepth
// Quatre niveaux.

fun count(rows: List<List<String>>): Int {
    var found = 0
    for (row in rows) {
        if (row.isNotEmpty()) {
            for (cell in row) {
                if (cell.isNotEmpty()) {
                    found++
                }
            }
        }
    }
    return found
}
