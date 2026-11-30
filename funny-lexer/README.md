# HW4 — промежуточное представление и оптимизации

Проект строит трехадресный IR из программы Funny, проверенной этапами HW2–HW3,
создает CFG и выполняет базовые оптимизации. Результат подготовки — IR до и
после оптимизаций, метрики и жадная раскраска временных.

## Требования

- JDK 21
- Maven 3.8 или новее

Все команды запускаются из каталога `funny-lexer`.

## Сборка и тесты

```bash
mvn verify
```

## Запуск

```bash
java -cp target/classes funny.IrMain examples/hw4-demo.funny
```

Вместо примера укажи путь к своему файлу `.funny`. Программа печатает IR до и
после оптимизаций, количество инструкций и временных, граф конфликтов и цвета.
При ошибках лексики, синтаксиса или типов диагностика выводится в терминал, IR
не строится.

Оптимизации включены по умолчанию; каждый проход можно отключить отдельно:

```bash
java -cp target/classes funny.IrMain examples/hw4-demo.funny --no-const-prop
java -cp target/classes funny.IrMain examples/hw4-demo.funny --no-algebraic
java -cp target/classes funny.IrMain examples/hw4-demo.funny --no-dce
```

Реализованы распространение и свёртка констант внутри базового блока,
алгебраические упрощения, удаление недостижимых блоков и мёртвых присваиваний.

## Графы CFG и конфликтов

Для экспорта в Graphviz DOT:

```bash
java -cp target/classes funny.IrMain examples/hw4-demo.funny \
  --cfg-dot target/cfg.dot \
  --interference-dot target/interference.dot
```

При установленном Graphviz DOT можно преобразовать в SVG:

```bash
dot -Tsvg target/cfg.dot -o target/cfg.svg
dot -Tsvg target/interference.dot -o target/interference.svg
```
