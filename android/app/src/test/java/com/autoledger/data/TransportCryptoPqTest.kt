package com.autoledger.data

import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMExtractor
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyGenerationParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyPairGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPrivateKeyParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPublicKeyParameters
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import java.util.Base64

class TransportCryptoPqTest {

    @Test
    fun pythonCrossLanguageVectorsMatchByteForByte() {
        val dec = Base64.getDecoder()

        val secret = "pq-cross-lang-secret"
        val kid = "kid00112233445566"
        val sid = "sid00112233445566778899aabbccdd"

        val srvXPub = dec.decode("G2w8yWvx7LNFN+J9kLLPt+qX+firGdT1z95eKpgTEjo=")
        val cliXSkBytes = dec.decode("MFVt7T84D0fd9vmTU7HF2qRtR6h2o0nY/Tz35tbrnm4=")
        val expectedSsX = dec.decode("S4xvncBRHDeGwIEUx7N79fI+3a+q++PPx8jip+zy2Wk=")

        val dkPqBytes = dec.decode(
            "bSO0Lcmp+qatX9BbqoVEFixctsQjf+A2oOGIwcyhNjlM9JqjnqnEcsS/K2DJ7fyt/3hRP7m+ZhtbGiMq/ipVAvM1Ktol2AFX" +
                "rgiJp2dW2MeBBNg5syqczBpabDFOQFOI2Nu8ZRc9gNBw9lUuGsYmTuizcQiJEGK3k2USj0Nj7tYwk4sym2wAgBd9rsgO7dN1AABBMLyb7ua8hMpfLdBJb" +
                "bdwzSge3jjMTkV54cEda1MK8pyYnfLPW5rMyRqBvwA8CSKdJ+uDp2zAgAe54tIBQdqdgmqfEjOtN6g9OUUPn4t84nBRHzBagxK6eDkUtzqlrfUybEQWZz" +
                "Fd0UKsGtq+uSa5qRGiLFAky3c+xEEkMLmav+I+KbV8AcViEWorjkNfN0ynBZdjKarMBUcBkMItRSWVu5g9HdRMejAJYoVS7/Qk68B8pYV8JNxp3HJa1Hx" +
                "4xIBtFDERy4cGfKg2VZmTnqSoInhjjzRdpDoXhhmb4dVYkjaWGQOenIEViVKhLLp06USuWDc3HktCmnFxBEUZXcd4ndhk7OUeOqzPGGMpwqUzjspH1MKj9" +
                "mhqbkE8ZbdCsjDOwAZvJnegZ1iXAVFABDZ7+cxeOKQO9JeyvXAHc9qZVTEFWztTtmRQQeDH7XuhTVKcC5lcjEFLKaSrZkeqvQZhluAKoMpA2IyHRNcATNV" +
                "s8tO8rhMfbCZQTOzDwyYz1Cl8ixmHEsPJAKYjL7BcaakbdNq//nwMomRYJpSnHSVd+3qoUVcoNZErIUBnJXdfUVm2DrOm9vXOR/fMPAcBQOKN9RETzxtQb" +
                "abKMoJ3VSE8VBjJYyEXRbV7ndEy3QK55KopuWp5CECQshoNb9vFsIxXMhHM6wS2XpdQ+qbNz0Cy9OglbzNv6qa7L4E+KxgCteabpPROIJgqK8gmwaQJLQd" +
                "F68pupwwHqUsWc+DFtHag91kXYjgrAmlzqzlTnGTO4WOlATzHmpkmOceR8wXBtFwG01Qbf4LJaykC3bzL64AXxGas75M7xSY5z8pRvFo05JKFRnYrBzKyY" +
                "lYblNHAEgZLiegy3jlbd/IPHaaewfwOq5OfyoNLZCW6b+mQLhYTh5aVJzIkZKyV2mo9MSwCcuNzfZsFtSC18AJVlDavqCpC+utnVeFBL7dGYTKGgXmUvZw" +
                "AVXxk1QtLuTOKrrd96XhvYDFDGAp3nRM8OVahy0QN/HchYCKkECI+cxq/y+Jgb8M726ozo0mLdspiOTGigOCc8VhDhEmsLWWQ6wFcx1FC/aYRIJk5HfKHS" +
                "GaGmiMwrbs5gRoh69dBBOOZAVUscCrCzASjqbVn89IDLTgAHBxHLukvQgEm6yEyRDEfFwaM3wNBRju3UwyV3+MErDsYSWi9kDWylpVnz/tohgB7OIYAMrjC" +
                "+HKVy1GNoInGeAzL/pZBgpSwucVO/QIBSuKu6Wk41Ug+PrKjs0eoALpoDCRzT7lL0WgRi0qssjQkZmlcZaUxptRabDfPEKVspiF6gCVdhEcH6/pdz/shZg" +
                "WmuJxfdAWRaHJTyeNCmkzPvKprOJFvmpYxTEUdemMtn1wdn8RUXNhPTlIC1HHLEugoDHq9RoBnKNZ3chSZTFC2Txk8ZlDLf9ehKHqUMPOgRwkZ87GO5gCrZ" +
                "nxEKFRAMXFn5oGEyHYsbNNAB8lwxBtasTJ63uR7kXSC3wVUC6dTHDemi/szk8u3BJQyN/S5MLpeQyE+odyNXqpUs+BGdpx/GzbNOIRrtwGWZcG4z1uZxkwY" +
                "qksS8sOQfmaq0vy3DiUHBJHDT0S6YqtJcvJkfvJtgaSzMGQK/siSrgFoAfQOZ5kq+gsfcfe2rDov6ZYHqbAgWzAZPYMJIPZ1V/J3wPxIVmdau6ZoRvFYyWw" +
                "JS2hkDKc3XpXPJLmKdei0AKBqeHCz8+e35/hpaggg0LF28xVdFXF7iWsiZlMQa6qvOwI2SGmxdjJNfEc0BTdiyeqeR2OUvBWCJMlG+caWoOw+kFM3sOsgG" +
                "9taDPTLoqZdi0sd4oK65gwAFrECd/Zm3QaqxlKG1Yo4M5F+v3yuTfp1/QR/k0QTknlK0fs8FXBzp9Se8NOChNJcBSdkQ9wZzBSrfcoHOhRUw1sJubPHZAqV" +
                "oiUMU6Zvu2ChIhp4vncSYJhjhzaBwXF2lbCagkootyogSxOqxRsuUTm8t8eoHDMlGOeHATYU+7xZTNu28aASdTI1BOdhuLiAvZdlxylt3wCsILOnlxVKP5A" +
                "vKMhtrnK+CNHPHfsxWHdapRTDIbZl99Z8v4xjUmmZG3rLGOUyj3kweCiZFNmSSKFYxfi0RzqEczWe/xJbF9Jgb7lTVAE4TfrGlWVTj/jFRmJKvqE/i3d+x" +
                "7zBbaMBvlON78esorByDIYukrcxG1BDYNzBJcsDT2GBoxyhehR0tSm7nBsErZIbf5KTYVwJZ5VcNPTFGyo7q4msrUYi2XMNeRGdAatpmttSvomI+2YEYEqM" +
                "2PFNe/qKuwoS2yAszyEyGWGB6OdnO9BSNvBKq/ORCsC0w9bME7twK/kcluBrCTLHCjhNVDCQrAHAH9Sxi2Zur/ptCPFislWHbwdWvcHEGGNY8kN7oZtqlGr" +
                "EjptEdsN4nWI9KhxJ4HUQntpSdKRCLmlRqgY5CjdxCVWXfshzYXQJJEMJRuqPyDedY0afKKMUJFG+gRsdlBeqHCSOArAcTDSdpyVQUXMsI5dB87JhydnORH" +
                "xiCmnIQfQorLaqnVrJHzOx+wqy8FUS5yYSCQsINdhW8oMKAbtuJ1ywUIOqtyplYeprQtxjU6BJJ8wxFdBxC8AMl0UcH/qpjghZl0AlrBdhgHh6v5eJr1Ua" +
                "JNMrMey9suqNCXPFrBR4APOChBEabqRfZMlJmvUlvlXFoRZWYQGx4mGLIlFzVWQTSTqMMqK0Zhi6zIYllDqkVkUgbpyRVULMuTy64gFeEqC2UMObgNYrSES" +
                "v9KeoOUoB1KESm0KTqfV9wlFC3GZsImZQnARcBuacr6RTWIu4q/fIYZIzJPw+ihl//qCHdCikpLmslfOEj5eISDkPONrLB3RxPCJV0MB6ROdfeHU7tfaQkg" +
                "Ia21EjUfgsbmITLRJ5Sxe4pfARNXWuVeL0lmBEJS9yHm0gXotmpV//3P0InETEUjtt1BP92kXqJf9A7x89LWFEtRx56IXliDSfunUNealkv7oidPjeDbhup" +
                "ixFMRVn4Ve8iTiBMRmTzS9qTI+D"
        )
        val ctPq = dec.decode(
            "Y0XUErV8Q6sH4dgAYPiQ9A2lSCxmIop9nWFQH/PSlgOIgQcoFMBiNtkpWhKKIvmuaVx5SIDEHr+Fsiy06I6F1U34NewwTfcVzgoYjJyef1zraEQVLWEFQmCq" +
                "6nCWgkhR8yf+JwiUm4cINkXsrReGj+jduHGzhCZNHvcM1bARfBJnQ9GUu5kNmJgFsGFpF43rYPaMqYCv+chbG4xtQ+S/CT/vDV5GRndF3ElKvncDH283xl" +
                "ucVHULNQX7W5QDV63sogY+qvgPN4sParwj/YwdHDSLqYtdkLSu+R8Vl7ITUAak6TB1NW52G8SAj5LM0mHts0zvR5QHtJUyVWhi0plzyODB5VLsBfFM+RFs" +
                "b0/mRRDMeVJ9QlrTDql0ITRtP9NS5dhGpztuWupC2NKPGOFfT0NS8oee6IsoSskDYHzvCC35VDvTkYX+W5uZ/4/7ajxqNBpCRsy4b8GReKKusN3rzAWR4Ms" +
                "BCRYe0sPvfH9Jv3FH5HKUNKdWW5iMKCEVY8lZ4+QlT0YPPb+YVSan6ZZkokDE47cdCorg+UY2ILmFmEgkkcovUYzTadUjoM/N1WsLzyEG5EhJaG1USUqEa" +
                "K3cnB2LSYmhaxZZmeyXoEAGXtVSYwCMHji3SBzJbT2Cot7eYTgOHXF4onst0NY0/ZgwkQDbctA/xcWmBW5chVyQmEItIiQ8MrMXbvTrjmD5xJX2Fj0w+ZpP" +
                "CiweLwAB3Q86IAj1B4Kngw+aNeU3SagmffdeBy4gUMgNbCyNDDpI5VR0nCvKm6ws9tebiDJOEde4v4OyFkwgo+aNoQS1IcPezwkvRnFoM1jbWHo7N4xgIPU" +
                "r/KM+riexvvnbTtteV8y6LwIqH5MzcGjvme2YMKcjtzse5atZCStGxnIZCRqfKw8xZdBfeyruVY2Uyi4H2NpoC9gtSSE/+9umaDOKJgjIFXby5KkWBvlPfx" +
                "3kG/Erxc6HuMXcceRJaAKtdXNXByBIntvhvrzdySTctJqXghwEPZATC+DDoCVUui7hoaxwYMHS5xtpQ6tcTF1tPPUsLj1/xZeNjHUyu3YAKt8PUvRmYD6XA" +
                "T90+334adPfi7sUf/9ZyW6MfKs/k4ix8hKA3HQAkfjbhCX1MSrOsp286pO7+x6aQEGo31l/gGAaOMsYL5ZfxZoRGbGOGeurv8hsceyRWF7DdiV8qRsqNFeX" +
                "OkjIa1q1TLRdtLLzP3fElMjnR3vC2eU7EsQYg++ydC/jguisWw5IepeOH4g3Q3voALkNRYgKzkOFWs/apXzs+GiD1mssUCi+FpyCbfAAZHCkVmi/LaKi7/" +
                "+xD6yo0anZ1sxee0LlbC0jx1HmekI5mtUwUtEnpY6LWmbfYya3IGkxPu89Yw8z/QH8/zf4UVg/ayHc8FOjN8dy3KvIFDFnD0lQ+Sii2k57zv/HXpimpDiO" +
                "taezFpSYTJLQ7wFnyVeJbu7g7yI="
        )
        val expectedSsPq = dec.decode("Dw1Nbi2tC5R0UntVw06D1W4Me/bUaTeNLQUrtdVJ37o=")
        val salt = dec.decode("ewUap/XLJJrrDDMGxRILkWZ4sVURrNUMvHIgtWoYykc=")
        val expectedSkey = dec.decode("UlsqW1c/sXj9Zpasv/vf1OQAHYebe9wIIE8I0F057ew=")
        val pyEnvV2 = """{"v":2,"sid":"sid00112233445566778899aabbccdd","iv":"2TzSQvT0RyKmwkXx","ct":"C5WdI/tVe7P0IxdX4L75o3UlE6RbhlVXNFl++Ny7LKbhbSyVgvZ7VIH9WI0d63DBoDocwlx9"}"""

        // 1. 验证 X25519 共享秘密与 Python 逐字节一致
        val cliPriv = X25519PrivateKeyParameters(cliXSkBytes, 0)
        val actualSsX = ByteArray(32)
        cliPriv.generateSecret(X25519PublicKeyParameters(srvXPub, 0), actualSsX, 0)
        assertArrayEquals(expectedSsX, actualSsX)

        // 2. 验证 Bouncy Castle FIPS 203 MLKEMExtractor 解封 Python 密文逐字节一致
        val dkParam = MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_768, dkPqBytes)
        val actualSsPq = MLKEMExtractor(dkParam).extractSecret(ctPq)
        assertArrayEquals(expectedSsPq, actualSsPq)

        // 3. 验证 HKDF-SHA256 派生会话密钥与 Python 逐字节一致
        val actualSkey = TransportCrypto.derivePqSessionKey(actualSsX, actualSsPq, secret, salt, kid)
        assertArrayEquals(expectedSkey, actualSkey)

        // 4. 验证 Kotlin 解密 Python v2 信封，以及双向加解密往返
        val decrypted = TransportCrypto.decryptEnvelopeV2(actualSkey, pyEnvV2)
        assertEquals(200, decrypted.getInt("status"))
        assertEquals("quantum-safe-ok", decrypted.getString("msg"))

        val kEnv = TransportCrypto.encryptEnvelopeV2(actualSkey, sid, JSONObject().put("path", "/api/auth/me"))
        val kDec = TransportCrypto.decryptEnvelopeV2(actualSkey, kEnv)
        assertEquals("/api/auth/me", kDec.getString("path"))
    }

    @Test
    fun hybridEncapsulateAndDecapsulateRoundTrip() {
        val rand = SecureRandom()
        val kpg = MLKEMKeyPairGenerator()
        kpg.init(MLKEMKeyGenerationParameters(rand, MLKEMParameters.ml_kem_768))
        val kp = kpg.generateKeyPair()
        val ek = (kp.public as MLKEMPublicKeyParameters).encoded
        val dk = kp.private as MLKEMPrivateKeyParameters

        val srvXPriv = X25519PrivateKeyParameters(rand)
        val srvXPub = srvXPriv.generatePublicKey().encoded

        val encap = TransportCrypto.encapsulatePqHybrid(srvXPub, ek)
        assertEquals(32, encap.clientX25519Pub.size)
        assertEquals(1088, encap.mlkemCt.size)

        val srvSsX = ByteArray(32)
        srvXPriv.generateSecret(X25519PublicKeyParameters(encap.clientX25519Pub, 0), srvSsX, 0)
        val srvSsPq = MLKEMExtractor(dk).extractSecret(encap.mlkemCt)

        assertArrayEquals(encap.ssX25519, srvSsX)
        assertArrayEquals(encap.ssMlkem, srvSsPq)
        assertTrue(TransportCrypto.derivePqSessionKey(srvSsX, srvSsPq, "s", TransportCrypto.randomBytes(32), "k1").size == 32)
    }
}
