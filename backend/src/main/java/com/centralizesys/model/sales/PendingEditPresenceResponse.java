package com.centralizesys.model.sales;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class PendingEditPresenceResponse {
    private Boolean activeByOther;
    private Long userId;
    private String userNombre;
    private LocalDateTime since;
}
