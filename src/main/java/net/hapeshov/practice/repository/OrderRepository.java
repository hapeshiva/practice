package net.hapeshov.practice.repository;

import net.hapeshov.practice.model.Order;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OrderRepository extends JpaRepository<Order, Long> {
}
