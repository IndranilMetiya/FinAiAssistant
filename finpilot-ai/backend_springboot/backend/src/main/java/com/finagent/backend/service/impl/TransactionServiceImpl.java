package com.finagent.backend.service.impl;

import com.finagent.backend.dto.request.TransactionRequest;
import com.finagent.backend.dto.response.TransactionResponse;
import com.finagent.backend.entity.Transaction;
import com.finagent.backend.exception.ResourceNotFoundException;
import com.finagent.backend.repository.TransactionRepository;
import com.finagent.backend.service.TransactionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class TransactionServiceImpl implements TransactionService {

    @Autowired
    private TransactionRepository transactionRepository;

    @Override
    public TransactionResponse createTransaction(TransactionRequest request) {

        Transaction transaction = new Transaction();

        transaction.setTransactionDate(request.getTransactionDate());
        transaction.setAmount(request.getAmount());
        transaction.setMerchant(request.getMerchant());
        transaction.setCategory(request.getCategory());
        transaction.setPaymentMethod(request.getPaymentMethod());
        transaction.setTransactionType(request.getTransactionType());
        transaction.setSource(request.getSource());
        transaction.setDescription(request.getDescription());

        // Save into database
        Transaction savedTransaction = transactionRepository.save(transaction);

        // Convert Entity -> Response DTO
        TransactionResponse response = new TransactionResponse();

        response.setId(savedTransaction.getId());
        response.setTransactionDate(savedTransaction.getTransactionDate());
        response.setAmount(savedTransaction.getAmount());
        response.setMerchant(savedTransaction.getMerchant());
        response.setCategory(savedTransaction.getCategory());
        response.setPaymentMethod(savedTransaction.getPaymentMethod());
        response.setTransactionType(savedTransaction.getTransactionType());
        response.setSource(savedTransaction.getSource());
        response.setDescription(savedTransaction.getDescription());
        response.setCreatedAt(savedTransaction.getCreatedAt());

        return response;    }

    @Override
    public List<TransactionResponse> getAllTransactions() {

        return transactionRepository.findAll()
                .stream()
                .map(this::mapToResponse)
                .toList();
    }

    @Override
    public TransactionResponse getTransactionById(Long id) {

        Transaction transaction = transactionRepository.findById(id)
                .orElseThrow(() ->
                        new ResourceNotFoundException("Transaction not found with id : " + id));

        return mapToResponse(transaction);
    }

    private TransactionResponse mapToResponse(Transaction transaction) {

        return TransactionResponse.builder()
                .id(transaction.getId())
                .transactionDate(transaction.getTransactionDate())
                .amount(transaction.getAmount())
                .merchant(transaction.getMerchant())
                .category(transaction.getCategory())
                .paymentMethod(transaction.getPaymentMethod())
                .transactionType(transaction.getTransactionType())
                .source(transaction.getSource())
                .description(transaction.getDescription())
                .createdAt(transaction.getCreatedAt())
                .build();
    }
}
