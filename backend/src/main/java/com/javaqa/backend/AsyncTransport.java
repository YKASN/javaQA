package com.javaqa.backend;

interface AsyncTransport {
    interface Delivery {String job();String hash();void ack()throws Exception;void renew()throws Exception;}
    void send(String kind,String job,String hash)throws Exception;
    Delivery receive(String kind)throws Exception;
}
