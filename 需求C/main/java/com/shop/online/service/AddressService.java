package com.shop.online.service;

import com.shop.online.dto.Requests;
import com.shop.online.dto.Views;
import com.shop.online.exception.BusinessException;
import com.shop.online.repository.AddressRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 收货地址簿。
 * 默认地址通过「锁定客户行 + 先清空再置位」保证同一客户至多一个默认地址。
 */
@Service
public class AddressService {

    private final AddressRepository addressRepository;

    public AddressService(AddressRepository addressRepository) {
        this.addressRepository = addressRepository;
    }

    public List<Views.AddressView> list(long customerId) {
        return addressRepository.findByCustomer(customerId).stream()
                .map(this::toView)
                .toList();
    }

    @Transactional
    public Views.AddressView create(long customerId, Requests.AddressSave request) {
        addressRepository.lockCustomer(customerId);
        boolean first = addressRepository.countByCustomer(customerId) == 0;
        boolean asDefault = first || Boolean.TRUE.equals(request.isDefault());
        if (asDefault) {
            addressRepository.clearDefault(customerId);
        }
        long id = addressRepository.insert(customerId,
                request.receiverName().trim(), request.receiverPhone().trim(),
                normalize(request.region()), request.detailAddress().trim(), asDefault);
        return getOwned(id, customerId);
    }

    @Transactional
    public Views.AddressView update(long customerId, long addressId, Requests.AddressSave request) {
        addressRepository.lockCustomer(customerId);
        getOwned(addressId, customerId);
        addressRepository.update(addressId, customerId,
                request.receiverName().trim(), request.receiverPhone().trim(),
                normalize(request.region()), request.detailAddress().trim());
        if (Boolean.TRUE.equals(request.isDefault())) {
            addressRepository.clearDefault(customerId);
            addressRepository.markDefault(addressId, customerId);
        }
        return getOwned(addressId, customerId);
    }

    @Transactional
    public void delete(long customerId, long addressId) {
        addressRepository.lockCustomer(customerId);
        getOwned(addressId, customerId);
        addressRepository.delete(addressId, customerId);
    }

    @Transactional
    public Views.AddressView setDefault(long customerId, long addressId) {
        addressRepository.lockCustomer(customerId);
        getOwned(addressId, customerId);
        addressRepository.clearDefault(customerId);
        addressRepository.markDefault(addressId, customerId);
        return getOwned(addressId, customerId);
    }

    /**
     * 下单时校验地址归属并返回地址行，供订单保存快照。
     */
    public AddressRepository.AddressRow requireOwned(long customerId, long addressId) {
        return addressRepository.findById(addressId)
                .filter(row -> row.customerId() == customerId)
                .orElseThrow(() -> BusinessException.notFound("收货地址不存在"));
    }

    private Views.AddressView getOwned(long addressId, long customerId) {
        AddressRepository.AddressRow row = addressRepository.findById(addressId)
                .filter(item -> item.customerId() == customerId)
                .orElseThrow(() -> BusinessException.notFound("收货地址不存在"));
        return toView(row);
    }

    private Views.AddressView toView(AddressRepository.AddressRow row) {
        return new Views.AddressView(
                row.id(),
                row.receiverName(),
                row.receiverPhone(),
                row.region(),
                row.detailAddress(),
                row.isDefault(),
                row.createdAt(),
                row.updatedAt());
    }

    private String normalize(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
