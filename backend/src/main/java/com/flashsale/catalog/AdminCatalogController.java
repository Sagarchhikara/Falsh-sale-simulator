package com.flashsale.catalog;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** SecurityConfig lets only admins reach /api/admin. */
@RestController
@RequestMapping("/api/admin")
class AdminCatalogController {

	record ProductRequest(@NotBlank String name, @NotBlank String description, @NotBlank String imageUrl,
			@NotNull @Positive Long pricePaise) {
	}

	private final CatalogService catalog;

	AdminCatalogController(CatalogService catalog) {
		this.catalog = catalog;
	}

	@GetMapping("/products")
	List<Product> products() {
		return catalog.products();
	}

	@PostMapping("/products")
	@ResponseStatus(HttpStatus.CREATED)
	Product createProduct(@Valid @RequestBody ProductRequest request) {
		return catalog.createProduct(request.name(), request.description(), request.imageUrl(), request.pricePaise());
	}

	@GetMapping("/sales")
	List<Sale> sales() {
		return catalog.adminSales();
	}

	@PostMapping("/sales")
	@ResponseStatus(HttpStatus.CREATED)
	Sale createSale(@Valid @RequestBody SaleRequest request) {
		return catalog.createSale(request);
	}

	@PutMapping("/sales/{id}")
	Sale editDraft(@PathVariable UUID id, @Valid @RequestBody SaleRequest request) {
		return catalog.editDraft(id, request);
	}

	@GetMapping("/sales/{id}/stats")
	CatalogService.SaleStats stats(@PathVariable UUID id) {
		return catalog.stats(id);
	}

	@PostMapping("/sales/{id}/publish")
	Sale publish(@PathVariable UUID id) {
		return catalog.publish(id);
	}

	@PostMapping("/sales/{id}/pause")
	Sale pause(@PathVariable UUID id) {
		return catalog.pause(id);
	}

	@PostMapping("/sales/{id}/resume")
	Sale resume(@PathVariable UUID id) {
		return catalog.resume(id);
	}

	@PostMapping("/sales/{id}/end")
	Sale end(@PathVariable UUID id) {
		return catalog.end(id);
	}
}
