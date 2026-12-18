package com.centralizesys.model.gastos;

import com.centralizesys.util.Constants;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@NoArgsConstructor
public class GastoCajaRequest {

    @NotNull(message = "El monto es obligatorio")
    @Positive(message = "El monto debe ser positivo")
    private Double monto = 0.0;

    public void setMonto(Double monto) {
        this.monto = (monto != null) ? monto : 0.0;
    }

    @NotBlank(message = "El motivo es obligatorio")
    private String motivo;

    // Si viene null, se usará el default asignado al instanciar
    private LocalDateTime fechaGasto = Constants.nowArt();

    public void setFechaGasto(LocalDateTime fechaGasto) {
        this.fechaGasto = (fechaGasto != null) ? fechaGasto : Constants.nowArt();
    }

    // Si viene null o vacío, se usará el nombre del usuario logueado
    private String personaInvolucrada;
    private Long compraId;
    private String categoria;
}
