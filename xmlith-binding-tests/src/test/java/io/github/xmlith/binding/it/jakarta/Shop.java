/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * See the NOTICE file distributed with this work for copyright ownership.
 */
package io.github.xmlith.binding.it.jakarta;

import jakarta.xml.bind.annotation.XmlAttribute;
import jakarta.xml.bind.annotation.XmlElement;
import jakarta.xml.bind.annotation.XmlElementWrapper;
import jakarta.xml.bind.annotation.XmlRootElement;
import jakarta.xml.bind.annotation.XmlType;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

@XmlRootElement(name = "Shop")
@XmlType(propOrder = {"title", "count", "items", "tags", "note", "rating", "flags"})
public class Shop {
    @XmlAttribute
    public String id;
    @XmlAttribute(name = "v")
    public Integer version;
    @XmlElement(name = "Title")
    public String title;
    @XmlElement(name = "Count")
    public BigInteger count;
    @XmlElement(name = "Item")
    public List<Item> items = new ArrayList<>();
    @XmlElementWrapper(name = "Tags")
    @XmlElement(name = "Tag")
    public List<String> tags;
    @XmlElement(name = "Note")
    public Note note;
    public Double rating;
    @XmlElement(name = "Flag")
    public List<Boolean> flags;

    @Override
    public String toString() {
        return "Shop{" + id + "," + version + "," + title + "," + count + "," + items + "," + tags + "," + note + "," + rating + "," + flags + "}";
    }
}
