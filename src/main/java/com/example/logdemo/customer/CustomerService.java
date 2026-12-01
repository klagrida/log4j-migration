package com.example.logdemo.customer;

import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CustomerService {

    private static final Logger log = LoggerFactory.getLogger(CustomerService.class);

    private final CustomerRepository repository;

    public CustomerService(CustomerRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public Customer register(String name, String email) {
        log.debug("Registering customer {}", email);
        if (repository.existsByEmail(email)) {
            DuplicateCustomerException ex = new DuplicateCustomerException(email);
            log.warn("Rejected duplicate registration for {}", email, ex);
            throw ex;
        }
        Customer saved = repository.save(new Customer(name, email));
        log.info("Registered customer id={} email={}", saved.getId(), email);
        return saved;
    }

    @Transactional(readOnly = true)
    public Optional<Customer> findByEmail(String email) {
        return repository.findByEmail(email);
    }
}
