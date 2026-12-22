package io.aawireless.wirelessaamanipulator.helpers.weather;

import io.aawireless.wirelessaamanipulator.services.MainTaskService;
import java.lang.reflect.Field;
import java.util.concurrent.ScheduledExecutorService;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class WeatherPublicationTest {
    @Test public void oldFetchCannotReplaceTemperatureOrDensityAfterRestart() throws Exception {
        MainTaskService service = mock(MainTaskService.class);
        service.running = true;
        Field field = OutsideTempService.class.getDeclaredField("sExec");
        field.setAccessible(true);
        try {
            OutsideTempService.start(service, null, null);
            ScheduledExecutorService first = (ScheduledExecutorService) field.get(null);
            OutsideTempService.stop();
            OutsideTempService.start(service, null, null);
            ScheduledExecutorService second = (ScheduledExecutorService) field.get(null);
            OutsideTempService.publishWeather(service, second, new OutsideTempService.Weather(21, 50, 1010));
            float density = OutsideTempService.getAirPressure();
            OutsideTempService.publishWeather(service, first, new OutsideTempService.Weather(31, 90, 900));
            assertEquals(21f, OutsideTempService.getTempC(), 0f);
            assertEquals(density, OutsideTempService.getAirPressure(), 0f);
        } finally {
            OutsideTempService.stop();
        }
    }
}
