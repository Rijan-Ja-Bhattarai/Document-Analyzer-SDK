package com.example.documentanalyzer

import android.graphics.Bitmap
import android.graphics.PointF

class DocumentAnalyzer {
    data class DocumentScore(
        val edgeScore: Int,
        val brightnessScore: Int,
        val glareScore: Int,
        val readabilityScore: Int,
        val averageScore: Float,
        val corners: List<PointF>?
    )

    data class Threshold(
        val passThreshold: Int = 70
    ) {
        companion object {
            val DEFAULT = Threshold()
        }
    }

    private var currentThreshold = Threshold.DEFAULT

    fun setThreshold(threshold: Threshold) {
        currentThreshold = threshold
    }

    /**
     * Core detection logic to be used in the SDK.
     * Calculates scores and finds corners.
     */
    fun analyzeFrame(bitmap: Bitmap): DocumentScore {
        val edgeScore = EdgeDetection.getEdgeScore(bitmap)
        val brightnessScore = BrightnessCalculator.getBrightnessScore(bitmap)
        val glareScore = GlareDetection.getGlareScore(bitmap)
        
        val initialAvg = (edgeScore + brightnessScore + glareScore) / 3f
        
        var readabilityScore = 0
        if (initialAvg > 50) {
            readabilityScore = DocumentReadability.getReadabilityScore(bitmap)
        }

        val finalAvg = (edgeScore + brightnessScore + glareScore + readabilityScore) / 4f
        val corners = EdgeDetection.detectFourCorneredContour(bitmap)

        return DocumentScore(
            edgeScore = edgeScore,
            brightnessScore = brightnessScore,
            glareScore = glareScore,
            readabilityScore = readabilityScore,
            averageScore = finalAvg,
            corners = corners
        )
    }

    fun isComplete(score: DocumentScore): Boolean {
        val t = currentThreshold.passThreshold
        return score.edgeScore >= t &&
                score.brightnessScore >= t &&
                score.glareScore >= t &&
                score.readabilityScore >= t
    }

    // --- Stubs / Placeholders ---
    fun setCameraFeed() {}
    fun captureCameraFrame() {}
    fun getDocumentScore(): DocumentScore? = null
    fun getPrioritizedLevel() {}
    fun getCapturedFrame() {}
    fun getCroppedFrame() {}
    fun getEdgesCoordinates() {}
}