package com.centralizesys.repository;

import com.centralizesys.BaseIntegrationTest;
import com.centralizesys.model.product.StockLocation;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class StockRepositoryTest extends BaseIntegrationTest {

    @Test
    @DisplayName("findByProductId returns stock rows in deterministic ascending ubicacion_id order")
    void findByProductId_ReturnsRowsOrderedByUbicacionIdAsc() {
        Long productId = createTestProduct("STOCK-ORD", 100.0, 0L);
        Long locA = stockRepository.createLocation("ORD-A");
        Long locB = stockRepository.createLocation("ORD-B");
        Long locC = stockRepository.createLocation("ORD-C");

        // Insert deliberately out of ubicacion_id order
        stockRepository.addStock(productId, locC, 3L);
        stockRepository.addStock(productId, locA, 1L);
        stockRepository.addStock(productId, locB, 2L);

        List<StockLocation> rows = stockRepository.findByProductId(productId);

        assertThat(rows).extracting(StockLocation::getUbicacionId).containsExactly(locA, locB, locC);
    }

    @Test
    @DisplayName("findByProductId returns an empty list when the product has no stock rows")
    void findByProductId_ReturnsEmptyWhenNoRows() {
        Long productId = createTestProduct("STOCK-EMPTY", 100.0, 0L);

        assertThat(stockRepository.findByProductId(productId)).isEmpty();
    }
}
