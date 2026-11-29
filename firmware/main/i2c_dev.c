#include "i2c_dev.h"
#include <string.h>
#include "bsp/esp-bsp.h"

#define I2C_TIMEOUT_MS 100

esp_err_t i2c_dev_add(uint8_t addr7, i2c_master_dev_handle_t *out)
{
    i2c_master_bus_handle_t bus = bsp_i2c_get_handle();
    if (!bus) return ESP_ERR_INVALID_STATE;
    const i2c_device_config_t cfg = {
        .dev_addr_length = I2C_ADDR_BIT_LEN_7,
        .device_address = addr7,
        .scl_speed_hz = 400000,
    };
    return i2c_master_bus_add_device(bus, &cfg, out);
}

bool i2c_dev_probe(uint8_t addr7)
{
    i2c_master_bus_handle_t bus = bsp_i2c_get_handle();
    return bus && i2c_master_probe(bus, addr7, I2C_TIMEOUT_MS) == ESP_OK;
}

esp_err_t i2c_dev_read(i2c_master_dev_handle_t dev, uint8_t reg, uint8_t *buf, size_t len)
{
    return i2c_master_transmit_receive(dev, &reg, 1, buf, len, I2C_TIMEOUT_MS);
}

esp_err_t i2c_dev_write(i2c_master_dev_handle_t dev, uint8_t reg, const uint8_t *buf, size_t len)
{
    uint8_t tmp[17];
    if (len > sizeof(tmp) - 1) return ESP_ERR_INVALID_SIZE;
    tmp[0] = reg;
    memcpy(&tmp[1], buf, len);
    return i2c_master_transmit(dev, tmp, len + 1, I2C_TIMEOUT_MS);
}

esp_err_t i2c_dev_read_u8(i2c_master_dev_handle_t dev, uint8_t reg, uint8_t *val)
{
    return i2c_dev_read(dev, reg, val, 1);
}

esp_err_t i2c_dev_write_u8(i2c_master_dev_handle_t dev, uint8_t reg, uint8_t val)
{
    return i2c_dev_write(dev, reg, &val, 1);
}

esp_err_t i2c_dev_update_bits(i2c_master_dev_handle_t dev, uint8_t reg, uint8_t mask, uint8_t value)
{
    uint8_t cur;
    esp_err_t err = i2c_dev_read_u8(dev, reg, &cur);
    if (err != ESP_OK) return err;
    uint8_t nv = (cur & ~mask) | (value & mask);
    if (nv == cur) return ESP_OK;
    return i2c_dev_write_u8(dev, reg, nv);
}
