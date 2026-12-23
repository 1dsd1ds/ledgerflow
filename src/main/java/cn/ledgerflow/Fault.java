package cn.ledgerflow;

class Fault extends RuntimeException {
    final int code;
    Fault(int code,String message) {super(message); this.code=code;}
    static Fault conflict(String message) {return new Fault(409,message);}
}
