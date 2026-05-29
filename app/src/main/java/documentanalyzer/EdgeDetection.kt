package documentanalyzer

import org.opencv.core.*
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc

fun detectFourCorneredContour(inputPath: String): Boolean {
    // 1. Load image in grayscale
    val src = Imgcodecs.imread(inputPath, Imgcodecs.IMREAD_GRAYSCALE)
    if (src.empty()) return false

    val gradX = Mat()
    val gradY = Mat()
    val absGradX = Mat()
    val absGradY = Mat()
    val sobelResult = Mat()
    val binary = Mat()

    try {
        // 2. Sobel Edge Detection (your existing logic)
        Imgproc.Sobel(src, gradX, CvType.CV_16S, 1, 0, 3)
        Core.convertScaleAbs(gradX, absGradX)

        Imgproc.Sobel(src, gradY, CvType.CV_16S, 0, 1, 3)
        Core.convertScaleAbs(gradY, absGradY)

        Core.addWeighted(absGradX, 0.5, absGradY, 0.5, 0.0, sobelResult)

        // 3. Threshold the Sobel result to get a clean binary image
        //    Pixels with edge strength > 50 become white (255), rest black (0)
        Imgproc.threshold(sobelResult, binary, 50.0, 255.0, Imgproc.THRESH_BINARY)

        // 4. Find contours from the binary edge map
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        Imgproc.findContours(
            binary,
            contours,
            hierarchy,
            Imgproc.RETR_EXTERNAL,   // Only outermost contours
            Imgproc.CHAIN_APPROX_SIMPLE
        )

        // 5. Check each contour for 4 corners
        for (contour in contours) {
            val contour2f = MatOfPoint2f(*contour.toArray())
            val approx = MatOfPoint2f()

            // Approximate the contour to a polygon
            // epsilon: max deviation from true contour — 2% of arc length is standard
            val epsilon = 0.02 * Imgproc.arcLength(contour2f, true)
            Imgproc.approxPolyDP(contour2f, approx, epsilon, true)

            val cornerCount = approx.total().toInt()
            val area = Imgproc.contourArea(contour)

            // 6. Filter: must have exactly 4 corners, be large enough to matter,
            //    and be convex (rules out non-rectangular 4-sided noise shapes)
            if (cornerCount == 4
                && area > 1000.0
                && Imgproc.isContourConvex(MatOfPoint(*approx.toArray()))
            ) {
                return true
            }
        }

    } finally {
        // 7. Release all Mats
        src.release()
        gradX.release()
        gradY.release()
        absGradX.release()
        absGradY.release()
        sobelResult.release()
        binary.release()
    }

    return false
}