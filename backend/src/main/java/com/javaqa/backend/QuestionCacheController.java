package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/python/question-cache")
class QuestionCacheController {
    @PostMapping("/{operation}") Object apply(@PathVariable String operation,@RequestBody JsonNode body,
            @RequestHeader("X-Backend-Execution-ID") String execution,@RequestHeader("X-Backend-Execution-Token") String token){
        throw new ApiException(410,"question_cache_orchestration_moved_to_java");
    }
}
