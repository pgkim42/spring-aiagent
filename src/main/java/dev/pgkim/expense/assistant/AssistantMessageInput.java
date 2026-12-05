package dev.pgkim.expense.assistant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 도우미에게 보내는 메시지 한 건. */
public record AssistantMessageInput(@NotBlank @Size(max = 2000) String message) {
}
