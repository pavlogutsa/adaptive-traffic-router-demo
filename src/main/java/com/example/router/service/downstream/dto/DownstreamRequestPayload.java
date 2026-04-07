package com.example.router.service.downstream.dto;

import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class DownstreamRequestPayload {
    private Map<String, Object> payload;
    private Map<String, String> headers;
}
