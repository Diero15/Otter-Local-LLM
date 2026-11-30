package com.example

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas unitarias puras (JUnit sin Robolectric) para LoopDetector.
 * Verifica tanto la detección real de bucles como la ausencia de falsos positivos
 * en prosa normal, tablas Markdown y bloques de código con líneas parecidas.
 */
class LoopDetectorTest {

    private val detector = LoopDetector()

    @Test
    fun `shouldCheck triggers every 32 tokens`() {
        assertFalse(detector.shouldCheck(0))
        assertFalse(detector.shouldCheck(15))
        assertTrue(detector.shouldCheck(32))
        assertFalse(detector.shouldCheck(33))
        assertTrue(detector.shouldCheck(64))
    }

    @Test
    fun `detects 3 or more consecutive identical lines and trims repeated tail`() {
        val loopingText = """
            Aquí tienes los pasos principales para configurar el servidor:
            Primero verifica que el puerto 8080 esté libre en tu red local.
            Primero verifica que el puerto 8080 esté libre en tu red local.
            Primero verifica que el puerto 8080 esté libre en tu red local.
        """.trimIndent()

        val result = detector.detect(loopingText)
        assertTrue("Debe detectar >=3 líneas consecutivas idénticas", result.detected)
        assertTrue(result.trimmedText.contains("Aquí tienes los pasos principales"))
        val occurrences = Regex("Primero verifica que el puerto 8080").findAll(result.trimmedText).count()
        assertTrue("Debe conservar solo la primera ocurrencia limpia", occurrences == 1)
    }

    @Test
    fun `detects 8-word ngram repeated 4 times in recent window`() {
        val phrase = "el modelo de lenguaje pequeño procesa cada palabra rápidamente"
        val loopingText = buildString {
            append("Introducción breve al tema. ")
            append("Primero explicamos cómo $phrase sin problemas. ")
            append("Además debemos recordar que $phrase en memoria local. ")
            append("También es útil notar que $phrase durante la inferencia. ")
            append("Por último repetimos que $phrase una vez más.")
        }

        val result = detector.detect(loopingText)
        assertTrue("Debe detectar n-grama de 8 palabras repetido 4 veces", result.detected)
        assertTrue(result.trimmedText.length < loopingText.length)
        assertTrue(result.trimmedText.contains("Introducción breve al tema."))
    }

    @Test
    fun `detects duplicated tail chunk immediately repeated`() {
        val chunk = "Esta es una explicación detallada sobre cómo funciona la memoria virtual en sistemas móviles modernos y por qué el kernel controla el intercambio."
        val loopingText = "Resumen inicial:\n$chunk\n$chunk"

        val result = detector.detect(loopingText)
        assertTrue("Debe detectar cola duplicada idéntica", result.detected)
        val count = Regex("memoria virtual en sistemas móviles modernos").findAll(result.trimmedText).count()
        assertTrue("Debe recortar la copia duplicada", count == 1)
    }

    @Test
    fun `does not false positive on normal Spanish prose`() {
        val normalProse = """
            La inteligencia artificial en dispositivos móviles permite ejecutar modelos de lenguaje
            directamente en la memoria RAM del teléfono sin depender de servidores externos.
            Esto ofrece ventajas importantes en privacidad, latencia predecible y funcionamiento sin conexión.

            Sin embargo, los teléfonos tienen recursos limitados en comparación con servidores en la nube.
            Por esa razón se utilizan técnicas como la cuantización de pesos (por ejemplo Q4_K_M),
            el mapeo en memoria mediante mmap y la reducción dinámica de la ventana de contexto.

            Elegir el tamaño adecuado del modelo según la RAM física disponible garantiza una
            experiencia fluida tanto para redactar textos como para probar scripts de Python o páginas HTML5.
        """.trimIndent()

        val result = detector.detect(normalProse)
        assertFalse("Prosa normal no debe disparar falso positivo: ${result.reason}", result.detected)
    }

    @Test
    fun `does not false positive on code with repeated closing braces and indentation`() {
        val codeWithBraces = """
            ```javascript
            function procesarMatriz(datos) {
                for (let i = 0; i < datos.length; i++) {
                    if (datos[i].activo) {
                        for (let j = 0; j < datos[i].items.length; j++) {
                            if (datos[i].items[j] > 0) {
                                console.log(datos[i].items[j]);
                            }
                        }
                    }
                }
            }
            ```
            Otro bloque con cierres seguidos:
            ```json
            {
                "a": {
                    "b": {
                        "c": {
                            "valor": 1
                        }
                    }
                }
            }
            ```
        """.trimIndent()

        val result = detector.detect(codeWithBraces)
        assertFalse("Código con llaves y sangría repetidas no debe dar falso positivo: ${result.reason}", result.detected)
    }

    @Test
    fun `does not false positive on markdown tables and structured html rows`() {
        val tableAndHtml = """
            | Modelo | Parámetros | Cuantización | RAM Recomendada |
            | --- | --- | --- | --- |
            | SmolLM2 | 135M | Q4_K_M | 550 MB |
            | Qwen 2.5 | 0.5B | Q4_K_M | 900 MB |
            | Llama 3.2 | 1B | Q4_0 | 1400 MB |
            | Qwen 2.5 | 1.5B | Q4_K_M | 1850 MB |
            | Gemma 2 | 2B | Q4_K_M | 2600 MB |

            ```html
            <table>
                <tr>
                    <td>Fila 1</td>
                    <td>Valor A</td>
                </tr>
                <tr>
                    <td>Fila 2</td>
                    <td>Valor B</td>
                </tr>
                <tr>
                    <td>Fila 3</td>
                    <td>Valor C</td>
                </tr>
                <tr>
                    <td>Fila 4</td>
                    <td>Valor D</td>
                </tr>
            </table>
            ```
        """.trimIndent()

        val result = detector.detect(tableAndHtml)
        assertFalse("Tablas Markdown y HTML estructurado no deben dar falso positivo: ${result.reason}", result.detected)
    }

    @Test
    fun `does not false positive on similar code statements with distinct values`() {
        val pythonScript = """
            ```python
            def calcular_estadisticas():
                numeros = [10, 20, 30, 40, 50]
                suma = sum(numeros)
                promedio = suma / len(numeros)
                minimo = min(numeros)
                maximo = max(numeros)
                print("Suma:", suma)
                print("Promedio:", promedio)
                print("Mínimo:", minimo)
                print("Máximo:", maximo)
                for indice, valor in enumerate(numeros):
                    print(f"Elemento {indice}: {valor}")

            if __name__ == "__main__":
                calcular_estadisticas()
            ```
        """.trimIndent()

        val result = detector.detect(pythonScript)
        assertFalse("Script Python normal no debe dar falso positivo: ${result.reason}", result.detected)
    }
}
