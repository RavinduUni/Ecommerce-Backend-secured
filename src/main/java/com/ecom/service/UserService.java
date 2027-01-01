package com.ecom.service;

import com.ecom.dto.User;
import com.ecom.dto.UserPrincipal;
import com.ecom.entity.UserEntity;
import com.ecom.enums.UserRole;
import com.ecom.exception.ApiException;
import com.ecom.mapper.UserMapper;
import com.ecom.repository.UserRepository;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class UserService {

    private final UserRepository repository;
    private final UserMapper userMapper;

    public UserService(UserRepository repository, UserMapper userMapper) {
        this.repository = repository;
        this.userMapper = userMapper;
    }

    @Transactional(readOnly = true)   // the address is loaded lazily while mapping
    public List<User> getAllUsers() {
        return repository.findAll().stream().map(userMapper::toUserDto).toList();
    }

    @Transactional(readOnly = true)
    public User getUserById(Long id) {
        return repository.findById(id)
                .map(userMapper::toUserDto)
                .orElseThrow(() -> ApiException.notFound("User not found."));
    }


    /**
     * Partial update. Password and email are never changed here (password would be
     * stored unhashed; email is the JWT subject). Role changes need an admin.
     */
    @Transactional
    public void updateUser(Long id, User updatedUser) {
        UserEntity existingUser = repository.findById(id)
                .orElseThrow(() -> ApiException.notFound("User not found."));
        updatedUser.setPassword(null);   // Choreo manages these three
        updatedUser.setEmail(null);
        updatedUser.setRole(null);
        userMapper.updateUserEntityFromDto(updatedUser, existingUser);
        repository.save(existingUser);
    }

}