package com.javaqa.backend;

public class ApiException extends RuntimeException {
    public final int status;
    public ApiException(int status, String code) { super(code); this.status = status; }
}
