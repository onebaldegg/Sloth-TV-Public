package com.example.livetv.data

/** Orders channel names the way people read them: ignoring capitals, and "Sports 2" before "Sports 10". */
object NameOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            if (a[i] in '0'..'9' && b[j] in '0'..'9') {
                var x = i
                var y = j
                while (x < a.length && a[x] in '0'..'9') x++
                while (y < b.length && b[y] in '0'..'9') y++
                val n = a.substring(i, x).trimStart('0')
                val m = b.substring(j, y).trimStart('0')
                val c = if (n.length != m.length) n.length - m.length else n.compareTo(m)
                if (c != 0) return c
                i = x
                j = y
            } else {
                val c = a[i].lowercaseChar().compareTo(b[j].lowercaseChar())
                if (c != 0) return c
                i++
                j++
            }
        }
        return (a.length - i) - (b.length - j)
    }
}
