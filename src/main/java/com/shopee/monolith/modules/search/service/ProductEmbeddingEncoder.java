package com.shopee.monolith.modules.search.service;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.google.genai.text.GoogleGenAiTextEmbeddingOptions;
import org.springframework.ai.google.genai.text.GoogleGenAiTextEmbeddingOptions.TaskType;

import java.util.List;

/** Embedding space used by product search and the persisted catalog vectors. */
final class ProductEmbeddingEncoder {

    static final String MODEL_VERSION = "gemini-embedding-001";
    static final int DIMENSIONS = 768;

    private ProductEmbeddingEncoder() {
    }

    static String encode(EmbeddingModel model, String text, TaskType taskType) {
        if (model == null) {
            throw new IllegalStateException("Embedding model is not available");
        }
        var options = GoogleGenAiTextEmbeddingOptions.builder()
                .model(MODEL_VERSION)
                .dimensions(DIMENSIONS)
                .taskType(taskType)
                .build();
        float[] vector = model.call(new EmbeddingRequest(List.of(text), options)).getResult().getOutput();
        if (vector == null || vector.length != DIMENSIONS) {
            throw new IllegalStateException("Expected an embedding with " + DIMENSIONS + " dimensions");
        }
        boolean nonZero = false;
        for (float coordinate : vector) {
            if (!Float.isFinite(coordinate)) {
                throw new IllegalStateException("Embedding contains a non-finite coordinate");
            }
            nonZero |= coordinate != 0;
        }
        if (!nonZero) {
            throw new IllegalStateException("Cosine similarity requires a non-zero embedding");
        }
        return EmbeddingIndexServiceImpl.toVectorLiteral(vector);
    }
}
