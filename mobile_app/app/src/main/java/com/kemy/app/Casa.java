package com.kemy.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Base64;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** "Estação de casa": um Android que fica em casa (celular velho, TV box) recebe pedidos CIFRADOS pela internet
 *  (ntfy.sh, grátis, sem conta) e manda o sinal de ligar (Wake-on-LAN) pro PC pela rede de casa.
 *  O segredo da casa vem do PC (só pra aparelhos pareados) — o ntfy só vê texto embaralhado. */
final class Casa {
    static final String NTFY = "https://ntfy.sh/";
    private static final SecureRandom RND = new SecureRandom();

    private Casa() { }

    /** Mesmo cofre da tela principal (chaves criptografadas pelo Android Keystore). */
    static SharedPreferences cofre(Context ctx) {
        try {
            String mestre = androidx.security.crypto.MasterKeys.getOrCreate(androidx.security.crypto.MasterKeys.AES256_GCM_SPEC);
            return androidx.security.crypto.EncryptedSharedPreferences.create("kemy_cofre", mestre, ctx,
                    androidx.security.crypto.EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    androidx.security.crypto.EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
        } catch (Exception e) {
            return ctx.getSharedPreferences("kemy", Context.MODE_PRIVATE);
        }
    }

    static boolean topicoOk(String t) { return t != null && t.matches("kemy-[\\w-]{10,60}"); }

    static boolean macOk(String m) { return m != null && m.matches("([0-9a-fA-F]{2}[:-]){5}[0-9a-fA-F]{2}"); }

    private static byte[] chave(String segredo) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(("kemy-casa-v1|" + segredo).getBytes(StandardCharsets.UTF_8));
    }

    static String novoId() {
        byte[] b = new byte[12];
        RND.nextBytes(b);
        return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    /** "C1.<id>.<iv+cifrado>" — AES-256-GCM, com o id como dado autenticado (não dá pra trocar de mensagem). */
    static String fechar(String segredo, String id, JSONObject obj) throws Exception {
        byte[] iv = new byte[12];
        RND.nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(chave(segredo), "AES"), new GCMParameterSpec(128, iv));
        c.updateAAD(id.getBytes(StandardCharsets.UTF_8));
        byte[] ct = c.doFinal(obj.toString().getBytes(StandardCharsets.UTF_8));
        byte[] tudo = new byte[12 + ct.length];
        System.arraycopy(iv, 0, tudo, 0, 12);
        System.arraycopy(ct, 0, tudo, 12, ct.length);
        return "C1." + id + "." + Base64.encodeToString(tudo, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    /** Devolve {id, json} ou null se não for nossa / estiver adulterada. */
    static Object[] abrir(String segredo, String msg) {
        try {
            if (msg == null || msg.length() > 4000) return null;
            String[] p = msg.trim().split("\\.");
            if (p.length != 3 || !"C1".equals(p[0]) || !p[1].matches("[\\w-]{8,32}")) return null;
            byte[] b = Base64.decode(p[2], Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
            if (b.length < 29) return null;
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(chave(segredo), "AES"), new GCMParameterSpec(128, b, 0, 12));
            c.updateAAD(p[1].getBytes(StandardCharsets.UTF_8));
            byte[] pt = c.doFinal(b, 12, b.length - 12);
            return new Object[]{p[1], new JSONObject(new String(pt, StandardCharsets.UTF_8))};
        } catch (Exception e) {
            return null;
        }
    }

    static void publicar(String topico, String linha) throws Exception {
        if (!topicoOk(topico)) throw new IllegalArgumentException("tópico inválido");
        HttpURLConnection c = (HttpURLConnection) new URL(NTFY + topico).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "text/plain");
        try (OutputStream os = c.getOutputStream()) { os.write(linha.getBytes(StandardCharsets.UTF_8)); }
        c.getResponseCode();
        c.disconnect();
    }

    /** Pacote mágico (Wake-on-LAN) em broadcast + direto pro último IP conhecido do PC. */
    static void wol(String mac, String pcUrl) throws Exception {
        if (!macOk(mac)) throw new IllegalArgumentException("mac inválido");
        String[] p = mac.split("[:-]");
        byte[] m = new byte[6];
        for (int i = 0; i < 6; i++) m[i] = (byte) Integer.parseInt(p[i], 16);
        byte[] pkt = new byte[6 + 16 * 6];
        for (int i = 0; i < 6; i++) pkt[i] = (byte) 0xff;
        for (int i = 6; i < pkt.length; i += 6) System.arraycopy(m, 0, pkt, i, 6);
        try (DatagramSocket ds = new DatagramSocket()) {
            ds.setBroadcast(true);
            for (int porta : new int[]{9, 7})
                for (int k = 0; k < 3; k++)
                    ds.send(new DatagramPacket(pkt, pkt.length, InetAddress.getByName("255.255.255.255"), porta));
            String host = pcUrl == null || pcUrl.isEmpty() ? null : Uri.parse(pcUrl).getHost();
            if (host != null && host.matches("(10|192\\.168|172\\.(1[6-9]|2\\d|3[01]))\\.[\\d.]+")) {
                String[] o = host.split("\\.");   // broadcast da sub-rede (/24) e direto pro IP
                ds.send(new DatagramPacket(pkt, pkt.length, InetAddress.getByName(o[0] + "." + o[1] + "." + o[2] + ".255"), 9));
                ds.send(new DatagramPacket(pkt, pkt.length, InetAddress.getByName(host), 9));
            }
        }
    }

    /** O PC já está de pé? (a Kemy dele abre a porta do celular) */
    static boolean pcRespondendo(String pcUrl) {
        try {
            Uri u = Uri.parse(pcUrl);
            if (u.getHost() == null) return false;
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(u.getHost(), u.getPort() > 0 ? u.getPort() : 8800), 1500);
                return true;
            }
        } catch (Exception e) {
            return false;
        }
    }
}
