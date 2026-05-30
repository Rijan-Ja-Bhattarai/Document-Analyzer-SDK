package com.example.documentanalyzer

import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions

fun isDocumentReadable(image: InputImage, onResult: (Boolean) -> Unit) {
    val recognizer = TextRecognition.getClient(
        DevanagariTextRecognizerOptions.Builder().build()
    )

    recognizer.process(image)
        .addOnSuccessListener { visionText ->
            if (visionText.textBlocks.isEmpty()) {
                onResult(false)
                recognizer.close()
                return@addOnSuccessListener
            }

            var totalConfidence = 0.0
            var charCount = 0

            for (block in visionText.textBlocks) {
                for (line in block.lines) {
                    for (element in line.elements) {
                        val confidence = element.confidence ?: continue
                        totalConfidence += confidence
                        charCount++
                    }
                }
            }

            val readable = if (charCount == 0) false else (totalConfidence / charCount) > 0.85
            onResult(readable)
            recognizer.close()
        }
        .addOnFailureListener {
            onResult(false)
            recognizer.close()
        }
}