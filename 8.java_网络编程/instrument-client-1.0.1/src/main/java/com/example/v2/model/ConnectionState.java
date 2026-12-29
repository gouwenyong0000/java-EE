package com.example.v2.model;

/** CLOSED 为不可逆终态。主动断开后需要显式 connect。 */
public enum ConnectionState {
    NEW, CONNECTING, CONNECTED, RECONNECTING, DISCONNECTED, CLOSING, CLOSED
}
