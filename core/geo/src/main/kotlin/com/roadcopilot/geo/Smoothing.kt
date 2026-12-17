package com.roadcopilot.geo

/**
 * Savitzky-Golay smoothing filter for uniformly sampled geometry. Polynomial least-squares fits
 * preserve curvature peaks better than a moving average. Coefficients are derived from the normal
 * equations of the Vandermonde matrix, so no magic constants are hard-coded.
 */
object SavitzkyGolay {
    private data class CoefficientKey(val windowSize: Int, val polyOrder: Int)
    private val cache = HashMap<CoefficientKey, Array<DoubleArray>>()

    /**
     * Returns a matrix C where C[row][j] is the weight of sample j of a window for the smoothed
     * value at position `row` in that window. Positions are centred: `x = j - (windowSize-1)/2`.
     */
    fun coefficients(windowSize: Int, polyOrder: Int): Array<DoubleArray> {
        require(windowSize >= 3 && windowSize % 2 == 1) { "windowSize must be odd and >= 3" }
        require(polyOrder >= 1 && polyOrder < windowSize) { "polyOrder must be in [1, windowSize)" }
        return cache.getOrPut(CoefficientKey(windowSize, polyOrder)) { computeCoefficients(windowSize, polyOrder) }
    }

    private fun computeCoefficients(windowSize: Int, polyOrder: Int): Array<DoubleArray> {
        val half = (windowSize - 1) / 2
        val cols = polyOrder + 1
        // Normal matrix A = V^T V, A[k][l] = sum_j x_j^(k+l)
        val normal = Array(cols) { DoubleArray(cols) }
        for (k in 0 until cols) for (l in 0 until cols) {
            var sum = 0.0
            for (j in 0 until windowSize) {
                val x = (j - half).toDouble()
                sum += Math.pow(x, (k + l).toDouble())
            }
            normal[k][l] = sum
        }
        val inverse = invert(normal)
        // Smoothed value at x_row: v(x_row)^T * beta with beta = (V^T V)^-1 V^T y.
        // Weight of sample j: sum_l v_l(x_row) * inverse[l][m] * V[j][m].
        return Array(windowSize) { row ->
            val xRow = (row - half).toDouble()
            val w = DoubleArray(cols)
            var rowPower = 1.0
            for (k in 0 until cols) {
                for (l in 0 until cols) w[l] += rowPower * inverse[k][l]
                rowPower *= xRow
            }
            DoubleArray(windowSize) { j ->
                val x = (j - half).toDouble()
                var sum = 0.0
                var power = 1.0
                for (l in 0 until cols) {
                    sum += power * w[l]
                    power *= x
                }
                sum
            }
        }
    }

    /** Smooths a sequence of local points. If the sequence is shorter than the window, returns it unchanged. */
    fun smooth(points: List<LocalPoint>, windowSize: Int = 7, polyOrder: Int = 3): List<LocalPoint> {
        val n = points.size
        if (n < windowSize || windowSize <= 1) return points
        val coeffs = coefficients(windowSize, polyOrder)
        val half = (windowSize - 1) / 2
        val out = ArrayList<LocalPoint>(n)
        val xs = DoubleArray(n)
        val ys = DoubleArray(n)
        for (i in 0 until n) {
            xs[i] = points[i].x
            ys[i] = points[i].y
        }
        val sx = DoubleArray(windowSize)
        val sy = DoubleArray(windowSize)
        for (i in 0 until n) {
            val (start, row) = when {
                i < half -> 0 to i
                i >= n - half -> (n - windowSize) to (i - (n - windowSize))
                else -> (i - half) to half
            }
            for (j in 0 until windowSize) {
                sx[j] = xs[start + j]
                sy[j] = ys[start + j]
            }
            val c = coeffs[row]
            var x = 0.0
            var y = 0.0
            for (j in 0 until windowSize) {
                x += c[j] * sx[j]
                y += c[j] * sy[j]
            }
            out.add(LocalPoint(x, y))
        }
        return out
    }

    /** Gauss-Jordan inversion with partial pivoting for small dense matrices. */
    internal fun invert(matrix: Array<DoubleArray>): Array<DoubleArray> {
        val n = matrix.size
        val a = Array(n) { i -> DoubleArray(2 * n) { j ->
            when {
                j < n -> matrix[i][j]
                j - n == i -> 1.0
                else -> 0.0
            }
        } }
        for (col in 0 until n) {
            var pivot = col
            for (row in col + 1 until n) if (Math.abs(a[row][col]) > Math.abs(a[pivot][col])) pivot = row
            require(Math.abs(a[pivot][col]) > 1e-12) { "Singular matrix" }
            if (pivot != col) {
                val tmp = a[pivot]; a[pivot] = a[col]; a[col] = tmp
            }
            val div = a[col][col]
            for (j in 0 until 2 * n) a[col][j] /= div
            for (row in 0 until n) {
                if (row == col) continue
                val factor = a[row][col]
                if (factor == 0.0) continue
                for (j in 0 until 2 * n) a[row][j] -= factor * a[col][j]
            }
        }
        return Array(n) { i -> DoubleArray(n) { j -> a[i][j + n] } }
    }
}

object Smoothing {
    /** Simple centred moving average keeping endpoints; used for scalar telemetry or elevation filtering. */
    fun movingAverage(values: DoubleArray, windowSize: Int): DoubleArray {
        if (windowSize <= 1 || values.size < windowSize) return values.copyOf()
        val half = windowSize / 2
        val out = DoubleArray(values.size)
        for (i in values.indices) {
            val from = (i - half).coerceAtLeast(0)
            val to = (i + half).coerceAtMost(values.size - 1)
            var sum = 0.0
            for (j in from..to) sum += values[j]
            out[i] = sum / (to - from + 1)
        }
        return out
    }

    /** Running median over a centred window, resistant to single outliers in elevation profiles. */
    fun medianFilter(values: List<Double?>, windowSize: Int = 3): List<Double?> {
        if (windowSize <= 1) return values
        val half = windowSize / 2
        return values.indices.map { i ->
            val window = (i - half..i + half).mapNotNull { j -> values.getOrNull(j) }.sorted()
            if (window.isEmpty()) null else window[window.size / 2]
        }
    }
}
