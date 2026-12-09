package com.everyonesoftware.tuber.tv;

import static org.junit.Assert.assertEquals;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class TvAccountQrTest {
    @Test public void renderedBitmapContainsTheActivationAddressAndNoDeviceCode() throws Exception {
        String address = "https://www.youtube.com/activate";
        var image = TvAccountPanel.activationQr(address);
        int size = image.getWidth();
        int[] pixels = new int[size * size];
        image.getPixels(pixels, 0, size, 0, 0, size, size);
        var source = new RGBLuminanceSource(size, size, pixels);
        assertEquals(address, new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(source))).getText());
    }
}
