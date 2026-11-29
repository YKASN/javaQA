package com.javaqa.backend;

class ModelGuardException extends ApiException {
    final long retryAfterSeconds;
    ModelGuardException(int status,String code,long retryMs){super(status,code);retryAfterSeconds=Math.max(1,(retryMs+999)/1000);}
}
