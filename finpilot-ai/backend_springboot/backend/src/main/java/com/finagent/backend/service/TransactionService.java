package com.finagent.backend.service;

import com.finagent.backend.dto.request.TransactionRequest;
import com.finagent.backend.dto.response.TransactionResponse;

import java.util.List;

public interface TransactionService {

    TransactionResponse createTransaction(TransactionRequest request);

    List<TransactionResponse> getAllTransactions();

    TransactionResponse getTransactionById(Long id);

}
